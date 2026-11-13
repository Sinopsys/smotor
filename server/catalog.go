// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package main

import (
	"context"
	"errors"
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
	omdb     *OMDb // nil without an OMDb key: no IMDb or Rotten Tomatoes ratings
	imageDir string
	client   *http.Client

	// After an OMDb failure (bad key, quota, outage) ratings wait until this time.
	ratingsRetryAt time.Time
}

const ratingsRetryDelay = 10 * time.Minute

func NewCatalog(engine *Engine, store *Store, tmdb *TMDB, omdb *OMDb, imageDir string) *Catalog {
	return &Catalog{engine: engine, store: store, tmdb: tmdb, omdb: omdb, imageDir: imageDir, client: &http.Client{Timeout: 30 * time.Second}}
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
		records, err := c.store.Records()
		if err != nil {
			log.Printf("read torrent records: %v", err)
			continue
		}
		for _, t := range c.engine.List() {
			// The magnet's display name can be anything; the real name arrives with the metadata.
			if !t.Ready {
				continue
			}
			meta, known, err := c.store.Meta(t.ID)
			if err != nil {
				log.Printf("read metadata for %s: %v", t.ID, err)
				continue
			}
			if !known {
				meta = c.lookup(ctx, t, records[t.ID])
			}
			if meta != nil && meta.MediaType == "tv" {
				c.fetchSeasons(ctx, t, meta)
			}
			if meta != nil && c.omdb != nil && meta.IMDbID != "" && !meta.RatingsChecked && time.Now().After(c.ratingsRetryAt) {
				c.addRatings(ctx, t.ID, meta)
			}
		}
	}
}

// lookup describes a torrent: by the entry the viewer pinned, else by the
// viewer's own name for it, else by the name its source gave it, else by the
// torrent's name.
func (c *Catalog) lookup(ctx context.Context, t TorrentInfo, record TorrentRecord) *Meta {
	var meta *Meta
	var err error
	switch {
	case record.MatchID != 0:
		meta, err = c.tmdb.ByID(ctx, record.MatchType, record.MatchID)
		if errors.Is(err, errTMDBNotFound) {
			meta, err = nil, nil
		}
	case record.Title != "":
		meta, err = c.tmdb.Lookup(ctx, record.Title)
	case record.Query != "":
		meta, err = c.tmdb.Lookup(ctx, record.Query)
	default:
		meta, err = c.tmdb.Lookup(ctx, t.Name)
	}
	if err != nil {
		log.Printf("tmdb lookup for %q: %v (will retry)", t.Name, err)
		return nil
	}
	if err := c.store.SaveMeta(t.ID, meta); err != nil {
		log.Printf("save metadata for %s: %v", t.ID, err)
		return nil
	}
	if meta != nil {
		log.Printf("matched %q to %q (%d)", t.Name, meta.Title, meta.Year)
	} else {
		log.Printf("no TMDB match for %q", t.Name)
	}
	return meta
}

// fetchSeasons makes sure the episode lists of every season present in the
// torrent are stored.
func (c *Catalog) fetchSeasons(ctx context.Context, t TorrentInfo, meta *Meta) {
	seen := map[int]bool{}
	for position, group := range videoGroups(t) {
		season, _ := episodeNumber(group.name, position)
		if seen[season] {
			continue
		}
		seen[season] = true
		if _, known, err := c.store.Season(meta.TMDBID, season); err != nil || known {
			continue
		}
		episodes, err := c.tmdb.Season(ctx, meta.TMDBID, season)
		if err != nil && !errors.Is(err, errTMDBNotFound) {
			log.Printf("tmdb season %d of %q: %v (will retry)", season, meta.Title, err)
			continue
		}
		if err := c.store.SaveSeason(meta.TMDBID, season, episodes); err != nil {
			log.Printf("save season %d of %q: %v", season, meta.Title, err)
			continue
		}
		log.Printf("season %d of %q: %d episode(s) described", season, meta.Title, len(episodes))
	}
}

func (c *Catalog) addRatings(ctx context.Context, id string, meta *Meta) {
	imdb, rottenTomatoes, err := c.omdb.Ratings(ctx, meta.IMDbID)
	if err != nil {
		c.ratingsRetryAt = time.Now().Add(ratingsRetryDelay)
		log.Printf("omdb ratings for %q: %v (next attempt in %s)", meta.Title, err, ratingsRetryDelay)
		return
	}
	meta.IMDbRating, meta.RottenTomatoes, meta.RatingsChecked = imdb, rottenTomatoes, true
	if err := c.store.SaveMeta(id, meta); err != nil {
		log.Printf("save ratings for %s: %v", id, err)
	}
}

var (
	imageSize = regexp.MustCompile(`^(w185|w300|w342|w500|w780|w1280|original)$`)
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
	serveCachedImage(w, r, c.client, "https://image.tmdb.org/t/p/"+size+"/"+file, filepath.Join(c.imageDir, size+"-"+file))
}

// serveCachedImage serves a remote image from disk, fetching it on first use.
func serveCachedImage(w http.ResponseWriter, r *http.Request, client *http.Client, remote, cached string) {
	if _, err := os.Stat(cached); err != nil {
		if err := download(client, remote, cached); err != nil {
			log.Printf("fetch image %s: %v", remote, err)
			http.Error(w, "image unavailable", http.StatusBadGateway)
			return
		}
	}
	w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	http.ServeFile(w, r, cached)
}

func download(client *http.Client, url, dest string) error {
	res, err := client.Get(url)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return &httpError{res.StatusCode}
	}
	// Write next to the destination and rename, so a half-downloaded file is never served.
	tmp, err := os.CreateTemp(filepath.Dir(dest), "download-*")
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
