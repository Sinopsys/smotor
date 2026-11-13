package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Discovery browses the Internet Archive's feature films: works in the public
// domain or released freely, each downloadable as a torrent that the Archive
// itself seeds over HTTP.
type Discovery struct {
	client   *http.Client
	imageDir string

	mu        sync.Mutex
	popular   []Found
	popularAt time.Time
}

// Found is one Internet Archive item.
type Found struct {
	ID          string `json:"id"` // the Archive's identifier
	Title       string `json:"title"`
	Year        int    `json:"year,omitempty"`
	Description string `json:"description,omitempty"`
	Image       string `json:"image"` // URL path on this server
	Added       bool   `json:"added"` // already in the library
}

const (
	popularLifetime = 24 * time.Hour
	discoverRows    = 40
)

var archiveID = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$`)

func NewDiscovery(imageDir string) *Discovery {
	return &Discovery{client: &http.Client{Timeout: 30 * time.Second}, imageDir: imageDir}
}

// Search finds films by words in the title. An empty query returns the most
// downloaded ones; that list is refreshed once a day.
func (d *Discovery) Search(ctx context.Context, query string) ([]Found, error) {
	query = strings.TrimSpace(query)
	if query != "" {
		return d.fetch(ctx, query)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.popular != nil && time.Since(d.popularAt) < popularLifetime {
		return d.popular, nil
	}
	found, err := d.fetch(ctx, "")
	if err != nil {
		if d.popular != nil {
			return d.popular, nil // yesterday's list beats none
		}
		return nil, err
	}
	d.popular, d.popularAt = found, time.Now()
	return found, nil
}

var searchWord = regexp.MustCompile(`[\p{L}\p{N}]+`)

func (d *Discovery) fetch(ctx context.Context, query string) ([]Found, error) {
	q := `mediatype:movies AND collection:feature_films AND format:"Archive BitTorrent"`
	// Only letters and digits reach the Archive's query language.
	if words := searchWord.FindAllString(query, -1); len(words) > 0 {
		q += " AND title:(" + strings.Join(words, " ") + ")"
	}
	params := url.Values{
		"q":      {q},
		"fl[]":   {"identifier", "title", "year", "description"},
		"sort[]": {"downloads desc"},
		"rows":   {strconv.Itoa(discoverRows)},
		"output": {"json"},
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://archive.org/advancedsearch.php?"+params.Encode(), nil)
	if err != nil {
		return nil, err
	}
	res, err := d.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("internet archive search: HTTP %d", res.StatusCode)
	}
	var body struct {
		Response struct {
			Docs []struct {
				Identifier  string          `json:"identifier"`
				Title       json.RawMessage `json:"title"`
				Year        json.RawMessage `json:"year"`
				Description json.RawMessage `json:"description"`
			} `json:"docs"`
		} `json:"response"`
	}
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		return nil, fmt.Errorf("internet archive search: %w", err)
	}
	found := []Found{}
	for _, doc := range body.Response.Docs {
		if !archiveID.MatchString(doc.Identifier) {
			continue
		}
		year, _ := strconv.Atoi(looseString(doc.Year))
		found = append(found, Found{
			ID:          doc.Identifier,
			Title:       looseString(doc.Title),
			Year:        year,
			Description: plainText(looseString(doc.Description)),
			Image:       "/api/discover/image/" + doc.Identifier,
		})
	}
	return found, nil
}

// looseString reads a field the Archive returns as a string, a number or a
// list of strings, depending on the item.
func looseString(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	var list []string
	if json.Unmarshal(raw, &list) == nil && len(list) > 0 {
		return list[0]
	}
	var n json.Number
	if json.Unmarshal(raw, &n) == nil {
		return n.String()
	}
	return ""
}

var htmlTag = regexp.MustCompile(`<[^>]*>`)

// plainText strips the markup uploaders put in descriptions and keeps a
// screenful of it.
func plainText(s string) string {
	s = strings.Join(strings.Fields(htmlTag.ReplaceAllString(s, " ")), " ")
	if runes := []rune(s); len(runes) > 600 {
		s = string(runes[:600]) + "…"
	}
	return s
}

// Torrent downloads the item's .torrent file.
func (d *Discovery) Torrent(ctx context.Context, id string) ([]byte, error) {
	if !archiveID.MatchString(id) {
		return nil, ErrNotFound
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://archive.org/download/"+id+"/"+id+"_archive.torrent", nil)
	if err != nil {
		return nil, err
	}
	res, err := d.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusNotFound {
		return nil, ErrNotFound
	}
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("internet archive torrent: HTTP %d", res.StatusCode)
	}
	return io.ReadAll(io.LimitReader(res.Body, maxTorrentFile))
}

// ServeImage serves an item's thumbnail through the disk cache.
func (d *Discovery) ServeImage(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !archiveID.MatchString(id) {
		http.NotFound(w, r)
		return
	}
	serveCachedImage(w, r, d.client, "https://archive.org/services/img/"+id, filepath.Join(d.imageDir, "ia-"+id))
}
