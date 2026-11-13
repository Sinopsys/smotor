package main

import (
	"context"
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

//go:embed web
var webFiles embed.FS

// maxTorrentFile bounds uploads; real .torrent files are far smaller.
const maxTorrentFile = 8 << 20

const (
	announcementKey = "announcement"
	maxAnnouncement = 200 // characters; it has to fit one line on a TV
)

type API struct {
	engine  *Engine
	store   *Store
	catalog *Catalog // nil when no TMDB token is configured
	selfURL string   // how ffprobe reaches this server's own streams

	probing sync.Mutex // one ffprobe at a time; each one pulls pieces from the swarm
}

// torrentView is a torrent as the clients see it: engine state plus metadata.
type torrentView struct {
	TorrentInfo
	Meta *Meta `json:"meta,omitempty"`
}

func (a *API) Routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/torrents", a.listTorrents)
	mux.HandleFunc("GET /api/titles", a.listTitles)
	mux.HandleFunc("GET /api/announcement", a.getAnnouncement)
	mux.HandleFunc("PUT /api/announcement", a.setAnnouncement)
	mux.HandleFunc("POST /api/torrents", a.addTorrent)
	mux.HandleFunc("DELETE /api/torrents/{id}", a.deleteTorrent)
	mux.HandleFunc("GET /api/torrents/{id}/files/{file}/media", a.media)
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

// listTitles is what the TV browses: torrents grouped into films and series.
func (a *API) listTitles(w http.ResponseWriter, r *http.Request) {
	meta, err := a.store.AllMeta()
	if err != nil {
		log.Printf("load metadata: %v", err)
	}
	addedAt, err := a.store.AddedAt()
	if err != nil {
		log.Printf("load torrent dates: %v", err)
	}
	titles := BuildTitles(a.engine.List(), titleSources{
		meta:    meta,
		addedAt: addedAt,
		season: func(tmdbID, season int) []EpisodeMeta {
			episodes, _, err := a.store.Season(tmdbID, season)
			if err != nil {
				log.Printf("load season %d of %d: %v", season, tmdbID, err)
			}
			return episodes
		},
		quality: func(torrentID string, file int) string {
			info, err := a.store.Probe(torrentID, file)
			if err != nil || info == nil || info.Video == nil {
				return ""
			}
			return resolutionName(info.Video.Width, info.Video.Height)
		},
	})
	writeJSON(w, http.StatusOK, titles)
}

// The announcement is one line of text every TV shows on its home screen;
// empty text means there is none.
func (a *API) getAnnouncement(w http.ResponseWriter, r *http.Request) {
	text, err := a.store.Setting(announcementKey)
	if err != nil {
		log.Printf("load announcement: %v", err)
	}
	writeJSON(w, http.StatusOK, map[string]string{"text": text})
}

func (a *API) setAnnouncement(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Text string `json:"text"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&body); err != nil {
		writeError(w, http.StatusBadRequest, "expected JSON body {\"text\": \"...\"}")
		return
	}
	text := strings.TrimSpace(body.Text)
	if len([]rune(text)) > maxAnnouncement {
		writeError(w, http.StatusBadRequest, fmt.Sprintf("the announcement is limited to %d characters", maxAnnouncement))
		return
	}
	if err := a.store.SetSetting(announcementKey, text); err != nil {
		log.Printf("save announcement: %v", err)
		writeError(w, http.StatusInternalServerError, "could not save the announcement")
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"text": text})
}

// addTorrent accepts a magnet link as JSON, or a .torrent file either as a
// form upload (field "torrent") or as the raw request body.
func (a *API) addTorrent(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, maxTorrentFile)
	contentType := r.Header.Get("Content-Type")

	var id, magnet string
	var metainfo []byte
	var err error
	switch {
	case strings.HasPrefix(contentType, "multipart/form-data"):
		file, _, ferr := r.FormFile("torrent")
		if ferr != nil {
			writeError(w, http.StatusBadRequest, "expected a .torrent file in the form field \"torrent\"")
			return
		}
		defer file.Close()
		metainfo, err = io.ReadAll(file)
		if err == nil {
			id, err = a.engine.AddMetainfo(metainfo)
		}
	case strings.HasPrefix(contentType, "application/x-bittorrent"):
		metainfo, err = io.ReadAll(r.Body)
		if err == nil {
			id, err = a.engine.AddMetainfo(metainfo)
		}
	default:
		var body struct {
			Magnet string `json:"magnet"`
		}
		if derr := json.NewDecoder(r.Body).Decode(&body); derr != nil || body.Magnet == "" {
			writeError(w, http.StatusBadRequest, "expected JSON body {\"magnet\": \"magnet:?...\"} or a .torrent file")
			return
		}
		magnet = body.Magnet
		id, err = a.engine.Add(magnet)
	}
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if err := a.store.SaveTorrent(id, magnet, metainfo); err != nil {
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

// media returns the tracks inside a file. The first call for a file runs
// ffprobe and can take a while on a cold torrent; the result is kept.
func (a *API) media(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	index, err := strconv.Atoi(r.PathValue("file"))
	if err != nil {
		writeError(w, http.StatusNotFound, "bad file index")
		return
	}
	switch err := a.engine.HasFile(id, index); {
	case errors.Is(err, ErrNoMetadata):
		writeError(w, http.StatusConflict, err.Error())
		return
	case err != nil:
		writeError(w, http.StatusNotFound, err.Error())
		return
	}

	a.probing.Lock()
	defer a.probing.Unlock()
	info, err := a.store.Probe(id, index)
	if err != nil {
		log.Printf("read probe of %s/%d: %v", id, index, err)
	}
	if info == nil {
		ctx, cancel := context.WithTimeout(r.Context(), 90*time.Second)
		defer cancel()
		info, err = Probe(ctx, fmt.Sprintf("%s/stream/%s/%d", a.selfURL, id, index))
		if err != nil {
			log.Printf("probe %s/%d: %v", id, index, err)
			writeError(w, http.StatusBadGateway, "could not read the file's tracks")
			return
		}
		if err := a.store.SaveProbe(id, index, info); err != nil {
			log.Printf("save probe of %s/%d: %v", id, index, err)
		}
	}
	writeJSON(w, http.StatusOK, info)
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
