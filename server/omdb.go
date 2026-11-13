package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// OMDb is where IMDb and Rotten Tomatoes ratings come from: TMDB does not
// carry them and Rotten Tomatoes has no public API of its own.
type OMDb struct {
	key    string
	client *http.Client
}

func NewOMDb(key string) *OMDb {
	return &OMDb{key: key, client: &http.Client{Timeout: 15 * time.Second}}
}

// Ratings returns zero for a rating OMDb does not have.
func (o *OMDb) Ratings(ctx context.Context, imdbID string) (imdb float64, rottenTomatoes int, err error) {
	q := url.Values{"i": {imdbID}, "apikey": {o.key}}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://www.omdbapi.com/?"+q.Encode(), nil)
	if err != nil {
		return 0, 0, err
	}
	res, err := o.client.Do(req)
	if err != nil {
		return 0, 0, err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusUnauthorized {
		return 0, 0, fmt.Errorf("omdb rejected the API key (not activated yet, mistyped, or over the daily limit)")
	}
	if res.StatusCode != http.StatusOK {
		return 0, 0, fmt.Errorf("omdb: HTTP %d", res.StatusCode)
	}
	var body struct {
		Response   string `json:"Response"`
		Error      string `json:"Error"`
		IMDbRating string `json:"imdbRating"`
		Ratings    []struct {
			Source string `json:"Source"`
			Value  string `json:"Value"`
		} `json:"Ratings"`
	}
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		return 0, 0, err
	}
	if body.Response != "True" {
		if strings.Contains(body.Error, "not found") || strings.Contains(body.Error, "Incorrect IMDb ID") {
			return 0, 0, nil
		}
		return 0, 0, fmt.Errorf("omdb: %s", body.Error)
	}
	imdb, _ = strconv.ParseFloat(body.IMDbRating, 64) // "N/A" stays zero
	for _, r := range body.Ratings {
		if r.Source == "Rotten Tomatoes" {
			rottenTomatoes, _ = strconv.Atoi(strings.TrimSuffix(r.Value, "%"))
		}
	}
	return imdb, rottenTomatoes, nil
}
