package main

import (
	"context"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"time"
)

// Catalog attaches posters and descriptions to torrents. Lookups happen in
// the background, once per torrent; a miss is remembered so it is not retried
// on every pass.
type Catalog struct {
	engine   *Engine
	store    *Store
	tmdb     *TMDB
	imageDir string
	client   *http.Client
}

func NewCatalog(engine *Engine, store *Store, tmdb *TMDB, imageDir string) *Catalog {
	return &Catalog{engine: engine, store: store, tmdb: tmdb, imageDir: imageDir, client: &http.Client{Timeout: 30 * time.Second}}
}

func (c *Catalog) Run(ctx context.Context) {
	tick := time.NewTicker(3 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		for _, t := range c.engine.List() {
			// The magnet's display name can be anything; the real name arrives with the metadata.
			if !t.Ready {
				continue
			}
			known, err := c.store.HasMeta(t.ID)
			if err != nil || known {
				continue
			}
			meta, err := c.tmdb.Lookup(ctx, t.Name)
			if err != nil {
				log.Printf("tmdb lookup for %q: %v (will retry)", t.Name, err)
				continue
			}
			if err := c.store.SaveMeta(t.ID, meta); err != nil {
				log.Printf("save metadata for %s: %v", t.ID, err)
			} else if meta != nil {
				log.Printf("matched %q to %q (%d)", t.Name, meta.Title, meta.Year)
			} else {
				log.Printf("no TMDB match for %q", t.Name)
			}
		}
	}
}

var (
	imageSize = regexp.MustCompile(`^(w342|w500|w780|w1280|original)$`)
	imageFile = regexp.MustCompile(`^[A-Za-z0-9]+\.(jpg|png)$`)
)

// ServeImage serves a TMDB image through a disk cache, so the TV only ever
// talks to this server and posters keep working offline.
func (c *Catalog) ServeImage(w http.ResponseWriter, r *http.Request) {
	size, file := r.PathValue("size"), r.PathValue("file")
	if !imageSize.MatchString(size) || !imageFile.MatchString(file) {
		http.NotFound(w, r)
		return
	}
	cached := filepath.Join(c.imageDir, size+"-"+file)
	if _, err := os.Stat(cached); err != nil {
		if err := c.download("https://image.tmdb.org/t/p/"+size+"/"+file, cached); err != nil {
			log.Printf("fetch image %s/%s: %v", size, file, err)
			http.Error(w, "image unavailable", http.StatusBadGateway)
			return
		}
	}
	w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	http.ServeFile(w, r, cached)
}

func (c *Catalog) download(url, dest string) error {
	res, err := c.client.Get(url)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return &httpError{res.StatusCode}
	}
	// Write next to the destination and rename, so a half-downloaded file is never served.
	tmp, err := os.CreateTemp(c.imageDir, "download-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if _, err := io.Copy(tmp, res.Body); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), dest)
}

type httpError struct{ status int }

func (e *httpError) Error() string { return "HTTP " + http.StatusText(e.status) }
