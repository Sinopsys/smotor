package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Meta is what the catalogue knows about a torrent beyond its files.
type Meta struct {
	Title    string   `json:"title"`
	Year     int      `json:"year,omitempty"`
	Overview string   `json:"overview,omitempty"`
	Poster   string   `json:"poster,omitempty"`   // URL path on this server
	Backdrop string   `json:"backdrop,omitempty"` // URL path on this server
	Runtime  int      `json:"runtime,omitempty"`  // minutes
	Genres   []string `json:"genres,omitempty"`

	Rating         float64 `json:"rating,omitempty"`         // TMDB users, 0-10
	IMDbRating     float64 `json:"imdbRating,omitempty"`     // 0-10
	RottenTomatoes int     `json:"rottenTomatoes,omitempty"` // critics, percent

	TMDBID    int    `json:"tmdbId,omitempty"`
	MediaType string `json:"mediaType,omitempty"` // "movie" or "tv"
	IMDbID    string `json:"imdbId,omitempty"`
	// RatingsChecked is set once OMDb was asked, so a title it does not know is not asked about forever.
	RatingsChecked bool `json:"ratingsChecked,omitempty"`
}

var errTMDBNotFound = errors.New("tmdb: not found")

type TMDB struct {
	token  string
	client *http.Client
}

func NewTMDB(token string) *TMDB {
	return &TMDB{token: token, client: &http.Client{Timeout: 15 * time.Second}}
}

type tmdbResult struct {
	ID           int     `json:"id"`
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
		TMDBID:    best.ID,
		MediaType: best.MediaType,
		Title:     best.title(),
		Year:      best.year(),
		Overview:  best.Overview,
		Rating:    best.VoteAverage,
	}
	if best.PosterPath != "" {
		meta.Poster = "/api/image/w342" + best.PosterPath
	}
	if best.BackdropPath != "" {
		meta.Backdrop = "/api/image/w1280" + best.BackdropPath
	}
	if err := t.addDetails(ctx, best, meta); err != nil {
		// The card is still worth showing without runtime and genres.
		log.Printf("tmdb details for %q: %v", meta.Title, err)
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

// addDetails fills in what the search result does not carry.
func (t *TMDB) addDetails(ctx context.Context, r *tmdbResult, meta *Meta) error {
	var details struct {
		Runtime        int   `json:"runtime"`
		EpisodeRunTime []int `json:"episode_run_time"`
		Genres         []struct {
			Name string `json:"name"`
		} `json:"genres"`
		IMDbID      string `json:"imdb_id"`
		ExternalIDs struct {
			IMDbID string `json:"imdb_id"`
		} `json:"external_ids"`
	}
	path := fmt.Sprintf("/3/%s/%d?language=ru-RU&append_to_response=external_ids", r.MediaType, r.ID)
	if err := t.get(ctx, path, &details); err != nil {
		return err
	}
	meta.Runtime = details.Runtime
	if meta.Runtime == 0 && len(details.EpisodeRunTime) > 0 {
		meta.Runtime = details.EpisodeRunTime[0]
	}
	for _, g := range details.Genres {
		meta.Genres = append(meta.Genres, g.Name)
	}
	meta.IMDbID = details.IMDbID
	if meta.IMDbID == "" {
		meta.IMDbID = details.ExternalIDs.IMDbID
	}
	return nil
}

// Season returns the catalogue's episode list for one season of a series.
func (t *TMDB) Season(ctx context.Context, tvID, season int) ([]EpisodeMeta, error) {
	var body struct {
		Episodes []struct {
			EpisodeNumber int    `json:"episode_number"`
			Name          string `json:"name"`
			Overview      string `json:"overview"`
			StillPath     string `json:"still_path"`
			Runtime       int    `json:"runtime"`
		} `json:"episodes"`
	}
	if err := t.get(ctx, fmt.Sprintf("/3/tv/%d/season/%d?language=ru-RU", tvID, season), &body); err != nil {
		return nil, err
	}
	episodes := make([]EpisodeMeta, 0, len(body.Episodes))
	for _, e := range body.Episodes {
		meta := EpisodeMeta{Number: e.EpisodeNumber, Name: e.Name, Overview: e.Overview, Runtime: e.Runtime}
		if e.StillPath != "" {
			meta.Still = "/api/image/w300" + e.StillPath
		}
		episodes = append(episodes, meta)
	}
	return episodes, nil
}

func (t *TMDB) search(ctx context.Context, query, language string) ([]tmdbResult, error) {
	q := url.Values{"query": {query}, "language": {language}, "include_adult": {"false"}}
	var body struct {
		Results []tmdbResult `json:"results"`
	}
	if err := t.get(ctx, "/3/search/multi?"+q.Encode(), &body); err != nil {
		return nil, err
	}
	return body.Results, nil
}

func (t *TMDB) get(ctx context.Context, pathAndQuery string, out any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://api.themoviedb.org"+pathAndQuery, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+t.token)
	req.Header.Set("Accept", "application/json")
	res, err := t.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusNotFound {
		return errTMDBNotFound
	}
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("tmdb: HTTP %d", res.StatusCode)
	}
	return json.NewDecoder(res.Body).Decode(out)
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
