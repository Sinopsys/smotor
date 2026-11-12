package main

import (
	"embed"
	"encoding/json"
	"errors"
	"io/fs"
	"log"
	"net/http"
	"strconv"
	"time"
)

//go:embed web
var webFiles embed.FS

type API struct {
	engine  *Engine
	store   *Store
	catalog *Catalog // nil when no TMDB token is configured
}

// torrentView is a torrent as the clients see it: engine state plus metadata.
type torrentView struct {
	TorrentInfo
	Meta *Meta `json:"meta,omitempty"`
}

func (a *API) Routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/torrents", a.listTorrents)
	mux.HandleFunc("POST /api/torrents", a.addTorrent)
	mux.HandleFunc("DELETE /api/torrents/{id}", a.deleteTorrent)
	mux.HandleFunc("GET /stream/{id}/{file}", a.stream)
	mux.HandleFunc("HEAD /stream/{id}/{file}", a.stream)
	if a.catalog != nil {
		mux.HandleFunc("GET /api/image/{size}/{file}", a.catalog.ServeImage)
	}

	web, err := fs.Sub(webFiles, "web")
	if err != nil {
		panic(err)
	}
	mux.Handle("GET /", http.FileServerFS(web))
	return mux
}

func (a *API) listTorrents(w http.ResponseWriter, r *http.Request) {
	meta, err := a.store.AllMeta()
	if err != nil {
		log.Printf("load metadata: %v", err)
	}
	torrents := a.engine.List()
	views := make([]torrentView, len(torrents))
	for i, t := range torrents {
		views[i] = torrentView{TorrentInfo: t, Meta: meta[t.ID]}
	}
	writeJSON(w, http.StatusOK, views)
}

func (a *API) addTorrent(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Magnet string `json:"magnet"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&body); err != nil || body.Magnet == "" {
		writeError(w, http.StatusBadRequest, "expected JSON body {\"magnet\": \"magnet:?...\"}")
		return
	}
	id, err := a.engine.Add(body.Magnet)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if err := a.store.SaveTorrent(id, body.Magnet); err != nil {
		log.Printf("save torrent %s: %v", id, err)
		writeError(w, http.StatusInternalServerError, "torrent added but could not be saved; it will be lost on restart")
		return
	}
	writeJSON(w, http.StatusCreated, map[string]string{"id": id})
}

func (a *API) deleteTorrent(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if err := a.engine.Remove(id); err != nil {
		if errors.Is(err, ErrNotFound) {
			writeError(w, http.StatusNotFound, err.Error())
			return
		}
		// The torrent itself is gone; only its files could not be removed.
		log.Printf("remove data of %s: %v", id, err)
	}
	if err := a.store.DeleteTorrent(id); err != nil {
		log.Printf("delete torrent %s from database: %v", id, err)
		writeError(w, http.StatusInternalServerError, "could not delete from database")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (a *API) stream(w http.ResponseWriter, r *http.Request) {
	index, err := strconv.Atoi(r.PathValue("file"))
	if err != nil {
		writeError(w, http.StatusNotFound, "bad file index")
		return
	}
	reader, contentType, err := a.engine.OpenFile(r.PathValue("id"), index)
	switch {
	case errors.Is(err, ErrNotFound):
		writeError(w, http.StatusNotFound, err.Error())
		return
	case errors.Is(err, ErrNoMetadata):
		writeError(w, http.StatusConflict, err.Error())
		return
	case err != nil:
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	defer reader.Close()

	// A read blocks until pieces arrive; closing the reader is what unblocks it
	// when the player goes away or seeks (it then opens a new connection).
	done := make(chan struct{})
	defer close(done)
	go func() {
		select {
		case <-r.Context().Done():
			reader.Close()
		case <-done:
		}
	}()

	w.Header().Set("Content-Type", contentType)
	http.ServeContent(w, r, "", time.Time{}, reader)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	if err := json.NewEncoder(w).Encode(v); err != nil {
		log.Printf("write response: %v", err)
	}
}

func writeError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]string{"error": message})
}
