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
	"sort"
	"strconv"
	"strings"
	"time"
)

// Meta is what the catalogue knows about a torrent beyond its files.
type Meta struct {
	Title         string   `json:"title"`
	OriginalTitle string   `json:"originalTitle,omitempty"`
	Year          int      `json:"year,omitempty"`
	Overview      string   `json:"overview,omitempty"`
	Poster        string   `json:"poster,omitempty"`   // URL path on this server
	Backdrop      string   `json:"backdrop,omitempty"` // URL path on this server
	Runtime       int      `json:"runtime,omitempty"`  // minutes
	Genres        []string `json:"genres,omitempty"`

	Rating         float64 `json:"rating,omitempty"`         // TMDB users, 0-10
	IMDbRating     float64 `json:"imdbRating,omitempty"`     // 0-10
	RottenTomatoes int     `json:"rottenTomatoes,omitempty"` // critics, percent

	Trailer    string      `json:"trailer,omitempty"` // YouTube video id
	Cast       []Person    `json:"cast,omitempty"`
	Directors  []string    `json:"directors,omitempty"` // creators, for a series
	Similar    []Related   `json:"similar,omitempty"`
	Collection *Collection `json:"collection,omitempty"`

	TMDBID    int    `json:"tmdbId,omitempty"`
	MediaType string `json:"mediaType,omitempty"` // "movie" or "tv"
	IMDbID    string `json:"imdbId,omitempty"`
	// RatingsChecked is set once OMDb was asked, so a title it does not know is not asked about forever.
	RatingsChecked bool `json:"ratingsChecked,omitempty"`
}

type Person struct {
	Name      string `json:"name"`
	Character string `json:"character,omitempty"`
	Photo     string `json:"photo,omitempty"` // URL path on this server
}

// Related is another catalogue entry: a recommendation, a part of a collection
// or a search result.
type Related struct {
	TMDBID    int    `json:"tmdbId"`
	MediaType string `json:"mediaType"`
	Title     string `json:"title"`
	Year      int    `json:"year,omitempty"`
	Poster    string `json:"poster,omitempty"`
}

// Collection is a set of films released as parts of one story.
type Collection struct {
	Name  string    `json:"name"`
	Parts []Related `json:"parts"`
}

var errTMDBNotFound = errors.New("tmdb: not found")

const (
	maxCast    = 12
	maxSimilar = 12
)

type TMDB struct {
	token  string
	client *http.Client
}

func NewTMDB(token string) *TMDB {
	return &TMDB{token: token, client: &http.Client{Timeout: 15 * time.Second}}
}

// tmdbEntry is the shape shared by search results, recommendations and
// collection parts. Films carry title and release_date, series name and
// first_air_date.
type tmdbEntry struct {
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

func (e tmdbEntry) title() string {
	if e.Title != "" {
		return e.Title
	}
	return e.Name
}

func (e tmdbEntry) year() int {
	date := e.ReleaseDate
	if date == "" {
		date = e.FirstAirDate
	}
	if len(date) >= 4 {
		y, _ := strconv.Atoi(date[:4])
		return y
	}
	return 0
}

func (e tmdbEntry) related(mediaType string) Related {
	if e.MediaType != "" {
		mediaType = e.MediaType
	}
	return Related{TMDBID: e.ID, MediaType: mediaType, Title: e.title(), Year: e.year(), Poster: imagePath("w342", e.PosterPath)}
}

// imagePath turns a TMDB image path into a path on this server.
func imagePath(size, tmdbPath string) string {
	if tmdbPath == "" {
		return ""
	}
	return "/api/image/" + size + tmdbPath
}

// Lookup finds the film or series a name refers to. It returns nil when TMDB
// has nothing that matches.
func (t *TMDB) Lookup(ctx context.Context, name string) (*Meta, error) {
	title, year := parseReleaseName(name)
	if title == "" {
		return nil, nil
	}
	results, err := t.search(ctx, title)
	if err != nil {
		return nil, err
	}
	best := pick(results, year)
	if best == nil {
		return nil, nil
	}
	return t.ByID(ctx, best.MediaType, best.ID)
}

// Search lists what a query could mean, for choosing a match by hand.
func (t *TMDB) Search(ctx context.Context, query string) ([]Related, error) {
	results, err := t.search(ctx, query)
	if err != nil {
		return nil, err
	}
	found := []Related{}
	for _, r := range results {
		if r.MediaType == "movie" || r.MediaType == "tv" {
			found = append(found, r.related(""))
		}
	}
	return found, nil
}

func (t *TMDB) search(ctx context.Context, query string) ([]tmdbEntry, error) {
	q := url.Values{"query": {query}, "language": {"ru-RU"}, "include_adult": {"false"}}
	var body struct {
		Results []tmdbEntry `json:"results"`
	}
	if err := t.get(ctx, "/3/search/multi?"+q.Encode(), &body); err != nil {
		return nil, err
	}
	return body.Results, nil
}

// tmdbDetails is the full description of one film or series, with the extras
// requested through append_to_response.
type tmdbDetails struct {
	tmdbEntry
	OriginalTitle  string `json:"original_title"`
	OriginalName   string `json:"original_name"`
	Runtime        int    `json:"runtime"`
	EpisodeRunTime []int  `json:"episode_run_time"`
	Genres         []struct {
		Name string `json:"name"`
	} `json:"genres"`
	IMDbID      string `json:"imdb_id"`
	ExternalIDs struct {
		IMDbID string `json:"imdb_id"`
	} `json:"external_ids"`
	CreatedBy []struct {
		Name string `json:"name"`
	} `json:"created_by"`
	BelongsToCollection *struct {
		ID   int    `json:"id"`
		Name string `json:"name"`
	} `json:"belongs_to_collection"`
	Videos struct {
		Results []struct {
			Site     string `json:"site"`
			Type     string `json:"type"`
			Key      string `json:"key"`
			Official bool   `json:"official"`
			Language string `json:"iso_639_1"`
		} `json:"results"`
	} `json:"videos"`
	Credits struct {
		Cast []struct {
			Name        string `json:"name"`
			Character   string `json:"character"`
			ProfilePath string `json:"profile_path"`
		} `json:"cast"`
		Crew []struct {
			Name string `json:"name"`
			Job  string `json:"job"`
		} `json:"crew"`
	} `json:"credits"`
	Recommendations struct {
		Results []tmdbEntry `json:"results"`
	} `json:"recommendations"`
}

// ByID describes one known TMDB entry in full.
func (t *TMDB) ByID(ctx context.Context, mediaType string, id int) (*Meta, error) {
	if mediaType != "movie" && mediaType != "tv" {
		return nil, fmt.Errorf("tmdb: unknown media type %q", mediaType)
	}
	var d tmdbDetails
	extras := "append_to_response=external_ids,videos,credits,recommendations&include_video_language=ru,en,null"
	path := fmt.Sprintf("/3/%s/%d?language=ru-RU&%s", mediaType, id, extras)
	if err := t.get(ctx, path, &d); err != nil {
		return nil, err
	}

	meta := &Meta{
		TMDBID:        id,
		MediaType:     mediaType,
		Title:         d.title(),
		OriginalTitle: d.OriginalTitle + d.OriginalName, // exactly one of them is set
		Year:          d.year(),
		Overview:      d.Overview,
		Rating:        d.VoteAverage,
		Poster:        imagePath("w342", d.PosterPath),
		Backdrop:      imagePath("w1280", d.BackdropPath),
		Runtime:       d.Runtime,
		IMDbID:        d.IMDbID,
		Trailer:       trailer(d),
	}
	if meta.OriginalTitle == meta.Title {
		meta.OriginalTitle = ""
	}
	if meta.Runtime == 0 && len(d.EpisodeRunTime) > 0 {
		meta.Runtime = d.EpisodeRunTime[0]
	}
	if meta.IMDbID == "" {
		meta.IMDbID = d.ExternalIDs.IMDbID
	}
	for _, g := range d.Genres {
		meta.Genres = append(meta.Genres, g.Name)
	}
	for _, c := range d.Credits.Cast {
		if len(meta.Cast) == maxCast {
			break
		}
		meta.Cast = append(meta.Cast, Person{Name: c.Name, Character: c.Character, Photo: imagePath("w185", c.ProfilePath)})
	}
	for _, c := range d.Credits.Crew {
		if c.Job == "Director" {
			meta.Directors = append(meta.Directors, c.Name)
		}
	}
	for _, c := range d.CreatedBy {
		meta.Directors = append(meta.Directors, c.Name)
	}
	for _, r := range d.Recommendations.Results {
		if len(meta.Similar) == maxSimilar {
			break
		}
		meta.Similar = append(meta.Similar, r.related(mediaType))
	}

	if meta.Overview == "" {
		// Not everything is described in Russian; English beats an empty card.
		var english tmdbEntry
		if err := t.get(ctx, fmt.Sprintf("/3/%s/%d?language=en-US", mediaType, id), &english); err == nil {
			meta.Overview = english.Overview
		}
	}
	if d.BelongsToCollection != nil {
		collection, err := t.collection(ctx, d.BelongsToCollection.ID)
		if err != nil {
			// The card is still worth showing without its siblings.
			log.Printf("tmdb collection of %q: %v", meta.Title, err)
		} else {
			meta.Collection = collection
		}
	}
	return meta, nil
}

// trailer picks the YouTube trailer to offer: a Russian one if there is any,
// else an official one, else the first.
func trailer(d tmdbDetails) string {
	best, bestScore := "", -1
	for _, v := range d.Videos.Results {
		if v.Site != "YouTube" || v.Type != "Trailer" {
			continue
		}
		score := 0
		if v.Language == "ru" {
			score += 2
		}
		if v.Official {
			score++
		}
		if score > bestScore {
			best, bestScore = v.Key, score
		}
	}
	return best
}

func (t *TMDB) collection(ctx context.Context, id int) (*Collection, error) {
	var body struct {
		Name  string      `json:"name"`
		Parts []tmdbEntry `json:"parts"`
	}
	if err := t.get(ctx, fmt.Sprintf("/3/collection/%d?language=ru-RU", id), &body); err != nil {
		return nil, err
	}
	collection := &Collection{Name: body.Name, Parts: []Related{}}
	for _, p := range body.Parts {
		collection.Parts = append(collection.Parts, p.related("movie"))
	}
	// Unreleased parts have no year; they go last.
	sort.SliceStable(collection.Parts, func(i, j int) bool {
		a, b := collection.Parts[i].Year, collection.Parts[j].Year
		return a != 0 && (b == 0 || a < b)
	})
	return collection, nil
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
		episodes = append(episodes, EpisodeMeta{
			Number: e.EpisodeNumber, Name: e.Name, Overview: e.Overview,
			Runtime: e.Runtime, Still: imagePath("w300", e.StillPath),
		})
	}
	return episodes, nil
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
func pick(results []tmdbEntry, year int) *tmdbEntry {
	var first *tmdbEntry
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
	bracketedYear = regexp.MustCompile(`[\[(]((19|20)\d\d)[\])]`)
	bracketed     = regexp.MustCompile(`\[[^\]]*\]|\([^)]*\)|\{[^}]*\}`)
	yearToken     = regexp.MustCompile(`^(19|20)\d\d$`)
	noiseToken    = regexp.MustCompile(`(?i)^(\d{3,4}[pi]|4k|uhd|hdr\d*|dv|bluray|blu-ray|bdrip|brrip|bdremux|remux|web|webrip|web-dl|webdl|hdtv|hdrip|dvdrip|dvd|x26[45]|h26[45]|hevc|avc|av1|xvid|divx|aac\d*|ac3|dts|flac|mp3|10bit|8bit|s\d{1,2}(e\d{1,3})?|season|complete|proper|repack|extended|unrated|multi|dub|rus|eng)$`)
	extension     = regexp.MustCompile(`(?i)\.(mkv|mp4|avi|mov|webm|m4v|ts)$`)
)

// parseReleaseName turns "Some.Film.2010.1080p.BluRay.x264-GROUP" into
// ("Some Film", 2010): everything from the year or the first technical tag on
// is dropped.
func parseReleaseName(name string) (title string, year int) {
	name = extension.ReplaceAllString(name, "")
	// A year in brackets is still a year; other bracketed text is noise.
	name = bracketedYear.ReplaceAllString(name, " $1 ")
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
