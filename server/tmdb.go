package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Meta is what the catalogue knows about a torrent beyond its files.
type Meta struct {
	Title    string  `json:"title"`
	Year     int     `json:"year,omitempty"`
	Overview string  `json:"overview,omitempty"`
	Poster   string  `json:"poster,omitempty"`   // URL path on this server
	Backdrop string  `json:"backdrop,omitempty"` // URL path on this server
	Rating   float64 `json:"rating,omitempty"`
}

type TMDB struct {
	token  string
	client *http.Client
}

func NewTMDB(token string) *TMDB {
	return &TMDB{token: token, client: &http.Client{Timeout: 15 * time.Second}}
}

type tmdbResult struct {
	MediaType    string  `json:"media_type"`
	Title        string  `json:"title"`
	Name         string  `json:"name"`
	ReleaseDate  string  `json:"release_date"`
	FirstAirDate string  `json:"first_air_date"`
	Overview     string  `json:"overview"`
	PosterPath   string  `json:"poster_path"`
	BackdropPath string  `json:"backdrop_path"`
	VoteAverage  float64 `json:"vote_average"`
}

func (r tmdbResult) title() string {
	if r.Title != "" {
		return r.Title
	}
	return r.Name
}

func (r tmdbResult) year() int {
	date := r.ReleaseDate
	if date == "" {
		date = r.FirstAirDate
	}
	if len(date) >= 4 {
		y, _ := strconv.Atoi(date[:4])
		return y
	}
	return 0
}

// Lookup finds the film or series a torrent name refers to. It returns nil
// when TMDB has nothing that matches.
func (t *TMDB) Lookup(ctx context.Context, torrentName string) (*Meta, error) {
	title, year := parseReleaseName(torrentName)
	if title == "" {
		return nil, nil
	}
	results, err := t.search(ctx, title, "ru-RU")
	if err != nil {
		return nil, err
	}
	best := pick(results, year)
	if best == nil {
		return nil, nil
	}
	meta := &Meta{
		Title:    best.title(),
		Year:     best.year(),
		Overview: best.Overview,
		Rating:   best.VoteAverage,
	}
	if best.PosterPath != "" {
		meta.Poster = "/api/image/w342" + best.PosterPath
	}
	if best.BackdropPath != "" {
		meta.Backdrop = "/api/image/w1280" + best.BackdropPath
	}
	if meta.Overview == "" {
		// Not everything is described in Russian; English beats an empty card.
		if english, err := t.search(ctx, title, "en-US"); err == nil {
			if match := pick(english, year); match != nil {
				meta.Overview = match.Overview
			}
		}
	}
	return meta, nil
}

func (t *TMDB) search(ctx context.Context, query, language string) ([]tmdbResult, error) {
	q := url.Values{"query": {query}, "language": {language}, "include_adult": {"false"}}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://api.themoviedb.org/3/search/multi?"+q.Encode(), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+t.token)
	req.Header.Set("Accept", "application/json")
	res, err := t.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("tmdb search: HTTP %d", res.StatusCode)
	}
	var body struct {
		Results []tmdbResult `json:"results"`
	}
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		return nil, err
	}
	return body.Results, nil
}

// pick prefers a film or series from the wanted year, else the first one.
func pick(results []tmdbResult, year int) *tmdbResult {
	var first *tmdbResult
	for i := range results {
		r := &results[i]
		if r.MediaType != "movie" && r.MediaType != "tv" {
			continue
		}
		if year != 0 && r.year() == year {
			return r
		}
		if first == nil {
			first = r
		}
	}
	return first
}

var (
	bracketed  = regexp.MustCompile(`\[[^\]]*\]|\([^)]*\)|\{[^}]*\}`)
	yearToken  = regexp.MustCompile(`^(19|20)\d\d$`)
	noiseToken = regexp.MustCompile(`(?i)^(\d{3,4}[pi]|4k|uhd|hdr\d*|dv|bluray|blu-ray|bdrip|brrip|bdremux|remux|web|webrip|web-dl|webdl|hdtv|hdrip|dvdrip|dvd|x26[45]|h26[45]|hevc|avc|av1|xvid|divx|aac\d*|ac3|dts|flac|mp3|10bit|8bit|s\d{1,2}(e\d{1,3})?|season|complete|proper|repack|extended|unrated|multi|dub|rus|eng)$`)
	extension  = regexp.MustCompile(`(?i)\.(mkv|mp4|avi|mov|webm|m4v|ts)$`)
)

// parseReleaseName turns "Some.Film.2010.1080p.BluRay.x264-GROUP" into
// ("Some Film", 2010): everything from the year or the first technical tag on
// is dropped.
func parseReleaseName(name string) (title string, year int) {
	name = extension.ReplaceAllString(name, "")
	// A year in brackets is still a year; other bracketed text is noise.
	name = regexp.MustCompile(`[\[(]((19|20)\d\d)[\])]`).ReplaceAllString(name, " $1 ")
	name = bracketed.ReplaceAllString(name, " ")
	fields := strings.FieldsFunc(name, func(r rune) bool { return r == '.' || r == '_' || r == ' ' || r == '+' })

	var words []string
	for i, f := range fields {
		if yearToken.MatchString(f) && i > 0 {
			year, _ = strconv.Atoi(f)
			break
		}
		if noiseToken.MatchString(f) {
			break
		}
		words = append(words, f)
	}
	title = strings.TrimRight(strings.Join(words, " "), " -")
	return title, year
}
