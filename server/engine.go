// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package main

import (
	"bytes"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/metainfo"
)

// readahead is how far past the playback position the engine keeps downloading.
const readahead = 48 << 20

var videoExt = map[string]string{
	".mkv":  "video/x-matroska",
	".mp4":  "video/mp4",
	".m4v":  "video/mp4",
	".mov":  "video/quicktime",
	".avi":  "video/x-msvideo",
	".webm": "video/webm",
	".ts":   "video/mp2t",
	".m2ts": "video/mp2t",
	".mpg":  "video/mpeg",
	".mpeg": "video/mpeg",
	".ogv":  "video/ogg",
	".wmv":  "video/x-ms-wmv",
}

var ErrNotFound = errors.New("torrent not found")
var ErrInUse = errors.New("the file is being played")
var ErrNoMetadata = errors.New("torrent metadata is not downloaded yet")

// Engine wraps the torrent client. Nothing is downloaded until a file is
// actually being read, and then only around the reader's position.
type Engine struct {
	client   *torrent.Client
	cacheDir string

	mu      sync.Mutex
	rates   map[metainfo.Hash]*rate
	readers map[string]int // open readers per "<torrent id>/<file index>"
	stop    chan struct{}
}

type rate struct {
	lastBytes int64
	perSecond int64
}

type FileInfo struct {
	Index int    `json:"index"`
	Path  string `json:"path"`
	Size  int64  `json:"size"`
	Video bool   `json:"video"`
}

type TorrentInfo struct {
	ID           string     `json:"id"`
	Name         string     `json:"name"`
	Ready        bool       `json:"ready"` // metadata is known, files can be listed and played
	Size         int64      `json:"size"`
	Completed    int64      `json:"completed"`
	Peers        int        `json:"peers"`
	Seeders      int        `json:"seeders"`
	DownloadRate int64      `json:"downloadRate"` // bytes per second
	Files        []FileInfo `json:"files"`
}

func NewEngine(cacheDir string) (*Engine, error) {
	cfg := torrent.NewDefaultClientConfig()
	cfg.DataDir = cacheDir
	cfg.DefaultStorage = newStorage(cacheDir)
	cfg.Seed = false
	cfg.ListenPort = 42069
	if os.Getenv("SMOTOR_TCP_ONLY") == "1" {
		// For networks (and test environments) where UDP does not work: no
		// uTP and no DHT, so peers come from trackers and web seeds only.
		cfg.DisableUTP = true
		cfg.NoDHT = true
	}
	client, err := torrent.NewClient(cfg)
	if err != nil {
		return nil, err
	}
	e := &Engine{
		client:   client,
		cacheDir: cacheDir,
		rates:    map[metainfo.Hash]*rate{},
		readers:  map[string]int{},
		stop:     make(chan struct{}),
	}
	go e.sampleRates()
	return e, nil
}

func (e *Engine) Close() {
	close(e.stop)
	e.client.Close()
}

// Add registers a magnet link and returns the torrent id (hex info hash).
// It does not wait for metadata.
func (e *Engine) Add(magnet string) (string, error) {
	t, err := e.client.AddMagnet(strings.TrimSpace(magnet))
	if err != nil {
		return "", fmt.Errorf("bad magnet link: %w", err)
	}
	return t.InfoHash().HexString(), nil
}

// AddMetainfo registers the contents of a .torrent file. Unlike a magnet link
// it carries the file list and any web seeds, so the torrent is ready at once.
func (e *Engine) AddMetainfo(data []byte) (string, error) {
	mi, err := metainfo.Load(bytes.NewReader(data))
	if err != nil {
		return "", fmt.Errorf("not a valid .torrent file: %w", err)
	}
	t, err := e.client.AddTorrent(mi)
	if err != nil {
		return "", fmt.Errorf("add torrent: %w", err)
	}
	return t.InfoHash().HexString(), nil
}

// HasWebSeeds reports whether a .torrent file names HTTP sources for its
// data. Such a torrent plays even when nobody is seeding it.
func HasWebSeeds(data []byte) bool {
	mi, err := metainfo.Load(bytes.NewReader(data))
	return err == nil && len(mi.UrlList) > 0
}

func (e *Engine) find(id string) (*torrent.Torrent, error) {
	var h metainfo.Hash
	if err := h.FromHexString(id); err != nil {
		return nil, ErrNotFound
	}
	t, ok := e.client.Torrent(h)
	if !ok {
		return nil, ErrNotFound
	}
	return t, nil
}

// Remove drops the torrent and deletes whatever it downloaded.
func (e *Engine) Remove(id string) error {
	t, err := e.find(id)
	if err != nil {
		return err
	}
	var dataPath string
	if info := t.Info(); info != nil {
		// The torrent's data lives in cacheDir/<name>. The name comes from the
		// network, so only delete when it resolves to a direct child of cacheDir.
		candidate := filepath.Join(e.cacheDir, cleanName(info.BestName()))
		if filepath.Dir(candidate) == filepath.Clean(e.cacheDir) {
			dataPath = candidate
		}
	}
	t.Drop()
	e.mu.Lock()
	delete(e.rates, t.InfoHash())
	e.mu.Unlock()
	if dataPath != "" {
		return removeAll(dataPath)
	}
	return nil
}

func (e *Engine) List() []TorrentInfo {
	torrents := e.client.Torrents()
	out := make([]TorrentInfo, 0, len(torrents))
	for _, t := range torrents {
		out = append(out, e.describe(t))
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}

func (e *Engine) describe(t *torrent.Torrent) TorrentInfo {
	stats := t.Stats()
	info := TorrentInfo{
		ID:      t.InfoHash().HexString(),
		Name:    t.Name(),
		Peers:   stats.ActivePeers,
		Seeders: stats.ConnectedSeeders,
		Files:   []FileInfo{},
	}
	e.mu.Lock()
	if r := e.rates[t.InfoHash()]; r != nil {
		info.DownloadRate = r.perSecond
	}
	e.mu.Unlock()

	if t.Info() == nil {
		return info
	}
	info.Ready = true
	info.Size = t.Length()
	info.Completed = t.BytesCompleted()
	for i, f := range t.Files() {
		_, video := videoExt[strings.ToLower(filepath.Ext(f.Path()))]
		info.Files = append(info.Files, FileInfo{Index: i, Path: f.DisplayPath(), Size: f.Length(), Video: video})
	}
	return info
}

// HasFile reports whether the torrent's metadata is known and it has that file.
func (e *Engine) HasFile(id string, index int) error {
	t, err := e.find(id)
	if err != nil {
		return err
	}
	if t.Info() == nil {
		return ErrNoMetadata
	}
	if index < 0 || index >= len(t.Files()) {
		return ErrNotFound
	}
	return nil
}

// OpenFile returns a seekable reader over one file of the torrent. Reading
// blocks until the needed pieces arrive; pieces near the position get priority.
func (e *Engine) OpenFile(id string, index int) (torrent.Reader, string, error) {
	t, err := e.find(id)
	if err != nil {
		return nil, "", err
	}
	if t.Info() == nil {
		return nil, "", ErrNoMetadata
	}
	files := t.Files()
	if index < 0 || index >= len(files) {
		return nil, "", ErrNotFound
	}
	f := files[index]
	r := f.NewReader()
	r.SetResponsive()
	r.SetReadahead(readahead)
	contentType := videoExt[strings.ToLower(filepath.Ext(f.Path()))]
	if contentType == "" {
		contentType = "application/octet-stream"
	}

	key := fileKey(id, index)
	e.mu.Lock()
	e.readers[key]++
	e.mu.Unlock()
	release := func() {
		e.mu.Lock()
		if e.readers[key]--; e.readers[key] <= 0 {
			delete(e.readers, key)
		}
		e.mu.Unlock()
	}
	return &countedReader{Reader: r, release: release}, contentType, nil
}

// countedReader tells the engine when a file stops being read, so that its
// data is never deleted from under a player.
type countedReader struct {
	torrent.Reader
	release func()
	once    sync.Once
}

func (r *countedReader) Close() error {
	r.once.Do(r.release)
	return r.Reader.Close()
}

func fileKey(id string, index int) string { return id + "/" + strconv.Itoa(index) }

// InUse reports whether anything is reading the file right now.
func (e *Engine) InUse(id string, index int) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.readers[fileKey(id, index)] > 0
}

// Streaming reports whether any file is being read right now, that is,
// whether something is playing.
func (e *Engine) Streaming() bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return len(e.readers) > 0
}

// CachedFile is one file of a torrent that has data on disk.
type CachedFile struct {
	TorrentID string
	Index     int
	Bytes     int64     // space it takes on disk
	ModTime   time.Time // when its data last changed
}

// CachedFiles lists the files that take up space in the cache.
func (e *Engine) CachedFiles() []CachedFile {
	var out []CachedFile
	for _, t := range e.client.Torrents() {
		if t.Info() == nil {
			continue
		}
		id := t.InfoHash().HexString()
		for i, f := range t.Files() {
			path, ok := e.pathOf(t, f)
			if !ok {
				continue
			}
			stat, err := os.Stat(path)
			if err != nil {
				continue
			}
			// A file is there at its full length as soon as it is touched;
			// what counts is how much of it is really on disk.
			if bytes := diskUsage(path, stat); bytes > 0 {
				out = append(out, CachedFile{TorrentID: id, Index: i, Bytes: bytes, ModTime: stat.ModTime()})
			}
		}
	}
	return out
}

// DropFileData deletes what was downloaded of one file. The torrent stays in
// the library; reading the file again downloads it again.
func (e *Engine) DropFileData(id string, index int) error {
	t, err := e.find(id)
	if err != nil {
		return err
	}
	if t.Info() == nil {
		return ErrNoMetadata
	}
	files := t.Files()
	if index < 0 || index >= len(files) {
		return ErrNotFound
	}
	if e.InUse(id, index) {
		return ErrInUse
	}
	f := files[index]
	path, ok := e.pathOf(t, f)
	if !ok {
		return fmt.Errorf("file %q of torrent %s lies outside the cache", f.DisplayPath(), id)
	}
	if err := dropData(path); err != nil && !os.IsNotExist(err) {
		return err
	}
	// The client still believes it has these pieces; re-checking them is what
	// makes it notice they are gone.
	for i := f.BeginPieceIndex(); i < f.EndPieceIndex(); i++ {
		t.Piece(i).VerifyData()
	}
	return nil
}

// pathOf is where the client keeps a file's data. Names come from the
// network, so a path that leaves the cache directory is refused.
func (e *Engine) pathOf(t *torrent.Torrent, f *torrent.File) (string, bool) {
	fileInfo := f.FileInfo()
	return insideDir(e.cacheDir, relPath(t.Info(), &fileInfo))
}

func (e *Engine) sampleRates() {
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	for {
		select {
		case <-e.stop:
			return
		case <-tick.C:
		}
		for _, t := range e.client.Torrents() {
			stats := t.Stats()
			now := stats.BytesReadUsefulData.Int64()
			e.mu.Lock()
			r := e.rates[t.InfoHash()]
			if r == nil {
				r = &rate{lastBytes: now}
				e.rates[t.InfoHash()] = r
			}
			r.perSecond = now - r.lastBytes
			r.lastBytes = now
			e.mu.Unlock()
		}
	}
}
