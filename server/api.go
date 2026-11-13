// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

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
	"os"
	"path/filepath"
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
	maxTitle        = 200
)

type API struct {
	engine    *Engine
	store     *Store
	cleaner   *Cleaner
	discovery *Discovery
	catalog   *Catalog // nil when no TMDB token is configured
	tmdb      *TMDB    // nil when no TMDB token is configured
	dataDir   string
	selfURL   string // how ffprobe reaches this server's own streams
	awake     *Awake
	presence  *Presence
	updates   *Updates
	quit      func() // stops the program; nil where the server is not the user's to stop

	probing sync.Mutex // one ffprobe at a time; each one pulls pieces from the swarm
}

// torrentView is a torrent as the clients see it: engine state plus metadata.
type torrentView struct {
	TorrentInfo
	Meta *Meta `json:"meta,omitempty"`
}

func (a *API) Routes() http.Handler {
	mux := http.NewServeMux()

	// What the TV browses and plays.
	mux.HandleFunc("GET /api/titles", a.listTitles)
	mux.HandleFunc("GET /api/torrents/{id}/files/{file}/media", a.media)
	mux.HandleFunc("GET /stream/{id}/{file}", a.stream)
	mux.HandleFunc("HEAD /stream/{id}/{file}", a.stream)
	mux.HandleFunc("GET /api/announcement", a.getAnnouncement)

	// What the viewer did.
	mux.HandleFunc("GET /api/state", a.getState)
	mux.HandleFunc("PUT /api/watch/{id}/{file}", a.saveWatch)
	mux.HandleFunc("PUT /api/finished", a.setFinished)
	mux.HandleFunc("PUT /api/lists/{list}/{title}", a.setListed)

	// Managing the library.
	mux.HandleFunc("GET /api/torrents", a.listTorrents)
	mux.HandleFunc("POST /api/torrents", a.addTorrent)
	mux.HandleFunc("DELETE /api/torrents/{id}", a.deleteTorrent)
	mux.HandleFunc("PUT /api/torrents/{id}/title", a.setTitle)
	mux.HandleFunc("PUT /api/torrents/{id}/match", a.setMatch)
	mux.HandleFunc("GET /api/tmdb/search", a.searchTMDB)
	mux.HandleFunc("PUT /api/announcement", a.setAnnouncement)
	mux.HandleFunc("GET /api/status", a.status)
	mux.HandleFunc("PUT /api/awake", a.setAwake)
	mux.HandleFunc("POST /api/quit", a.quitProgram)
	mux.HandleFunc("GET /api/log", a.showLog)

	// Finding something new.
	mux.HandleFunc("GET /api/discover", a.discover)
	mux.HandleFunc("POST /api/discover/{id}", a.addDiscovered)
	mux.HandleFunc("GET /api/discover/image/{id}", a.discovery.ServeImage)

	// Updating the TV app.
	mux.HandleFunc("GET /api/app", a.appVersion)
	mux.HandleFunc("GET /app.apk", a.appFile)

	if a.catalog != nil {
		mux.HandleFunc("GET /api/image/{size}/{file}", a.catalog.ServeImage)
	}
	web, err := fs.Sub(webFiles, "web")
	if err != nil {
		panic(err)
	}
	mux.Handle("GET /", http.FileServerFS(web))
	return NewGuard().Wrap(a.presence.Watch(mux))
}

// ---- browsing ----

// listTitles is what the TV browses: torrents grouped into films and series.
func (a *API) listTitles(w http.ResponseWriter, r *http.Request) {
	meta, err := a.store.AllMeta()
	if err != nil {
		log.Printf("load metadata: %v", err)
	}
	records, err := a.store.Records()
	if err != nil {
		log.Printf("load torrent records: %v", err)
	}
	titles := BuildTitles(a.engine.List(), titleSources{
		meta:    meta,
		records: records,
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

// media returns the tracks inside a file. The first call for a file runs
// ffprobe and can take a while on a cold torrent; the result is kept.
func (a *API) media(w http.ResponseWriter, r *http.Request) {
	id, index, ok := a.fileFromPath(w, r)
	if !ok {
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

// fileFromPath reads {id} and {file} and checks that the file exists,
// answering the request itself when it does not.
func (a *API) fileFromPath(w http.ResponseWriter, r *http.Request) (id string, index int, ok bool) {
	id = r.PathValue("id")
	index, err := strconv.Atoi(r.PathValue("file"))
	if err != nil {
		writeError(w, http.StatusNotFound, "bad file index")
		return "", 0, false
	}
	switch err := a.engine.HasFile(id, index); {
	case errors.Is(err, ErrNoMetadata):
		writeError(w, http.StatusConflict, err.Error())
		return "", 0, false
	case err != nil:
		writeError(w, http.StatusNotFound, err.Error())
		return "", 0, false
	}
	return id, index, true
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

// ---- what the viewer did ----

// viewerState is everything personal the TV needs in one request.
type viewerState struct {
	Watch     map[string]WatchEntry `json:"watch"`
	Favorites []string              `json:"favorites"`
	Later     []string              `json:"later"`
}

func (a *API) getState(w http.ResponseWriter, r *http.Request) {
	watch, err := a.store.Watch()
	if err == nil {
		var favorites, later []string
		if favorites, err = a.store.Listed("favorite"); err == nil {
			if later, err = a.store.Listed("later"); err == nil {
				writeJSON(w, http.StatusOK, viewerState{Watch: watch, Favorites: favorites, Later: later})
				return
			}
		}
	}
	log.Printf("load viewer state: %v", err)
	writeError(w, http.StatusInternalServerError, "could not load the watch history")
}

// The first half minute does not count as started, and the last five percent
// counts as finished.
const (
	startedAfterMs  = 30_000
	finishedPercent = 95
)

func (a *API) saveWatch(w http.ResponseWriter, r *http.Request) {
	id, index, ok := a.fileFromPath(w, r)
	if !ok {
		return
	}
	var body struct {
		PositionMs int64 `json:"positionMs"`
		DurationMs int64 `json:"durationMs"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<12)).Decode(&body); err != nil || body.DurationMs <= 0 || body.PositionMs < 0 {
		writeError(w, http.StatusBadRequest, "expected JSON body {\"positionMs\": n, \"durationMs\": n}")
		return
	}
	finished := body.PositionMs >= body.DurationMs*finishedPercent/100
	if !finished && body.PositionMs <= startedAfterMs {
		// Opening a file and leaving at once changes nothing, including an earlier "finished".
		w.WriteHeader(http.StatusNoContent)
		return
	}
	entry := WatchEntry{PositionMs: body.PositionMs, DurationMs: body.DurationMs, WatchedAt: time.Now().UnixMilli(), Finished: finished}
	if finished {
		entry.PositionMs = 0
	}
	if err := a.store.SaveWatch(fileKey(id, index), entry); err != nil {
		log.Printf("save watch position of %s/%d: %v", id, index, err)
		writeError(w, http.StatusInternalServerError, "could not save the position")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (a *API) setFinished(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Keys     []string `json:"keys"`
		Finished bool     `json:"finished"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&body); err != nil || len(body.Keys) == 0 {
		writeError(w, http.StatusBadRequest, "expected JSON body {\"keys\": [\"<torrent>/<file>\"], \"finished\": bool}")
		return
	}
	for _, key := range body.Keys {
		id, file, found := strings.Cut(key, "/")
		index, err := strconv.Atoi(file)
		if !found || err != nil || a.engine.HasFile(id, index) != nil {
			writeError(w, http.StatusBadRequest, "unknown file "+key)
			return
		}
	}
	if err := a.store.SetFinished(body.Keys, body.Finished); err != nil {
		log.Printf("mark %d file(s) finished=%v: %v", len(body.Keys), body.Finished, err)
		writeError(w, http.StatusInternalServerError, "could not save the mark")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (a *API) setListed(w http.ResponseWriter, r *http.Request) {
	list, title := r.PathValue("list"), r.PathValue("title")
	if list != "favorite" && list != "later" {
		writeError(w, http.StatusNotFound, "unknown list")
		return
	}
	var body struct {
		On bool `json:"on"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<12)).Decode(&body); err != nil {
		writeError(w, http.StatusBadRequest, "expected JSON body {\"on\": bool}")
		return
	}
	if err := a.store.SetListed(title, list, body.On); err != nil {
		log.Printf("set %s on list %s: %v", title, list, err)
		writeError(w, http.StatusInternalServerError, "could not save the list")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// ---- managing the library ----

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

// setTitle gives a torrent the viewer's own name; an empty one restores the
// catalogue's.
func (a *API) setTitle(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Title string `json:"title"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<14)).Decode(&body); err != nil {
		writeError(w, http.StatusBadRequest, "expected JSON body {\"title\": \"...\"}")
		return
	}
	title := strings.TrimSpace(body.Title)
	if len([]rune(title)) > maxTitle {
		writeError(w, http.StatusBadRequest, fmt.Sprintf("a title is limited to %d characters", maxTitle))
		return
	}
	a.answerUpdate(w, a.store.SetTitle(r.PathValue("id"), title), "rename")
}

// setMatch pins a torrent to a TMDB entry; tmdbId 0 goes back to matching by name.
func (a *API) setMatch(w http.ResponseWriter, r *http.Request) {
	var body struct {
		TMDBID    int    `json:"tmdbId"`
		MediaType string `json:"mediaType"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<12)).Decode(&body); err != nil || body.TMDBID < 0 {
		writeError(w, http.StatusBadRequest, "expected JSON body {\"tmdbId\": n, \"mediaType\": \"movie\"|\"tv\"}")
		return
	}
	if body.TMDBID == 0 {
		body.MediaType = ""
	} else if body.MediaType != "movie" && body.MediaType != "tv" {
		writeError(w, http.StatusBadRequest, "mediaType must be \"movie\" or \"tv\"")
		return
	}
	a.answerUpdate(w, a.store.SetMatch(r.PathValue("id"), body.TMDBID, body.MediaType), "set the match of")
}

func (a *API) answerUpdate(w http.ResponseWriter, err error, action string) {
	switch {
	case errors.Is(err, ErrNotFound):
		writeError(w, http.StatusNotFound, err.Error())
	case err != nil:
		log.Printf("%s torrent: %v", action, err)
		writeError(w, http.StatusInternalServerError, "could not save the change")
	default:
		w.WriteHeader(http.StatusNoContent)
	}
}

func (a *API) searchTMDB(w http.ResponseWriter, r *http.Request) {
	if a.tmdb == nil {
		writeError(w, http.StatusServiceUnavailable, "TMDB is not configured on the server")
		return
	}
	query := strings.TrimSpace(r.URL.Query().Get("q"))
	if query == "" {
		writeJSON(w, http.StatusOK, []Related{})
		return
	}
	found, err := a.tmdb.Search(r.Context(), query)
	if err != nil {
		log.Printf("tmdb search %q: %v", query, err)
		writeError(w, http.StatusBadGateway, "TMDB did not answer")
		return
	}
	writeJSON(w, http.StatusOK, found)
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

// status is the admin page's overview: storage and the published app build.
func (a *API) status(w http.ResponseWriter, r *http.Request) {
	app, _ := a.readAppVersion()
	writeJSON(w, http.StatusOK, map[string]any{
		"disk":        a.cleaner.Status(a.dataDir),
		"keepWatched": a.cleaner.keepWatched,
		"app":         app,
		"tvs":         a.presence.Connected(),
		"awake":       a.awake.Status(),
		"desktop":     desktop,
		"version":     version,
		"update":      a.newerRelease(r.Context()),
	})
}

// newerRelease is nil in a container, which is updated by rebuilding it.
func (a *API) newerRelease(ctx context.Context) *Release {
	if !desktop {
		return nil
	}
	return a.updates.Newer(ctx)
}

func (a *API) setAwake(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Mode string `json:"mode"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeError(w, http.StatusBadRequest, "expected a JSON body")
		return
	}
	if body.Mode != awakeOff && body.Mode != awakePlaying && body.Mode != awakeAlways {
		writeError(w, http.StatusBadRequest, "mode is off, playing or always")
		return
	}
	if err := a.awake.SetMode(body.Mode); err != nil {
		log.Printf("save sleep setting: %v", err)
	}
	writeJSON(w, http.StatusOK, a.awake.Status())
}

// showLog serves the log of a desktop copy, the previous run first: when
// something went wrong, that is usually the run that was just restarted.
func (a *API) showLog(w http.ResponseWriter, r *http.Request) {
	if !desktop {
		writeError(w, http.StatusNotFound, "this server's log is the container's output")
		return
	}
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	for _, part := range []struct{ name, heading string }{
		{"smotor.previous.log", "===== предыдущий запуск ====="},
		{"smotor.log", "===== этот запуск ====="},
	} {
		data, err := os.ReadFile(filepath.Join(a.dataDir, part.name))
		if err != nil {
			continue
		}
		// The end is what matters; a long run's log would not fit a page.
		if limit := 400 << 10; len(data) > limit {
			data = data[len(data)-limit:]
		}
		fmt.Fprintf(w, "%s\n%s\n", part.heading, data)
	}
}

// quitProgram stops a desktop copy; the page is the only way out where
// there is no tray icon.
func (a *API) quitProgram(w http.ResponseWriter, r *http.Request) {
	if a.quit == nil {
		writeError(w, http.StatusForbidden, "this server is not stopped from its page")
		return
	}
	w.WriteHeader(http.StatusNoContent)
	go func() {
		time.Sleep(300 * time.Millisecond) // let the answer leave first
		a.quit()
	}()
}

// ---- finding something new ----

func (a *API) discover(w http.ResponseWriter, r *http.Request) {
	found, err := a.discovery.Search(r.Context(), r.URL.Query().Get("q"))
	if err != nil {
		log.Printf("internet archive search: %v", err)
		writeError(w, http.StatusBadGateway, "the Internet Archive did not answer")
		return
	}
	records, err := a.store.Records()
	if err != nil {
		log.Printf("load torrent records: %v", err)
	}
	added := map[string]bool{}
	for _, record := range records {
		added[record.Origin] = true
	}
	// The cached popular list is shared; mark a copy.
	out := make([]Found, len(found))
	for i, f := range found {
		f.Added = added["ia:"+f.ID]
		out[i] = f
	}
	writeJSON(w, http.StatusOK, out)
}

// addDiscovered adds an Internet Archive item to the library. The optional
// body names it, which helps the catalogue find the right poster.
func (a *API) addDiscovered(w http.ResponseWriter, r *http.Request) {
	archive := r.PathValue("id")
	var body struct {
		Title string `json:"title"`
		Year  int    `json:"year"`
	}
	// The body is optional, so a decode failure only means "no name given".
	_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<14)).Decode(&body)

	data, err := a.discovery.Torrent(r.Context(), archive)
	switch {
	case errors.Is(err, ErrNotFound):
		writeError(w, http.StatusNotFound, "the Internet Archive has no torrent for this item")
		return
	case err != nil:
		log.Printf("fetch torrent of %s: %v", archive, err)
		writeError(w, http.StatusBadGateway, "the Internet Archive did not answer")
		return
	}
	if !HasWebSeeds(data) {
		// Without the Archive's own HTTP source the torrent depends on chance seeders.
		writeError(w, http.StatusUnprocessableEntity, "this item's torrent has no HTTP source, so it may never download")
		return
	}
	id, err := a.engine.AddMetainfo(data)
	if err != nil {
		writeError(w, http.StatusBadGateway, err.Error())
		return
	}
	if err := a.store.SaveTorrent(id, "", data); err != nil {
		log.Printf("save torrent %s: %v", id, err)
		writeError(w, http.StatusInternalServerError, "torrent added but could not be saved; it will be lost on restart")
		return
	}
	query := strings.TrimSpace(body.Title)
	if query != "" && body.Year > 0 {
		query += " " + strconv.Itoa(body.Year)
	}
	if err := a.store.SetOrigin(id, "ia:"+archive, query); err != nil {
		log.Printf("record origin of %s: %v", id, err)
	}
	writeJSON(w, http.StatusCreated, map[string]string{"id": id})
}

// ---- updating the TV app ----

// AppVersion describes the build `make publish` put on the server.
type AppVersion struct {
	VersionCode int    `json:"versionCode"`
	VersionName string `json:"versionName"`
	Size        int64  `json:"size"`
}

// appDir is where the TV app's build lies: published into the data directory
// (make publish), or, for a desktop copy, shipped next to the program, so that
// replacing the program's folder also brings the TVs a new app.
func (a *API) appDir() string {
	if desktop && fileExists(filepath.Join(programDir(), "smotor-tv.apk")) {
		return programDir()
	}
	return filepath.Join(a.dataDir, "app")
}

func (a *API) readAppVersion() (*AppVersion, error) {
	data, err := os.ReadFile(filepath.Join(a.appDir(), "version.json"))
	if err != nil {
		return nil, err
	}
	version := &AppVersion{}
	if err := json.Unmarshal(data, version); err != nil {
		return nil, err
	}
	stat, err := os.Stat(filepath.Join(a.appDir(), "smotor-tv.apk"))
	if err != nil {
		return nil, err
	}
	version.Size = stat.Size()
	return version, nil
}

func (a *API) appVersion(w http.ResponseWriter, r *http.Request) {
	version, err := a.readAppVersion()
	if err != nil {
		writeError(w, http.StatusNotFound, "no app build has been published to this server")
		return
	}
	writeJSON(w, http.StatusOK, version)
}

func (a *API) appFile(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/vnd.android.package-archive")
	http.ServeFile(w, r, filepath.Join(a.appDir(), "smotor-tv.apk"))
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
