package main

import (
	"context"
	"encoding/json"
	"net/http"
	"sync"
	"time"
)

// version is stamped by the build (see the Makefile); "dev" is anything
// built by hand, which never looks for updates.
var version = "dev"

const (
	projectURL  = "https://github.com/Sinopsys/smotor"
	releasesURL = "https://api.github.com/repos/Sinopsys/smotor/releases/latest"
)

// Release is a newer official build than the one running.
type Release struct {
	Version string `json:"version"`
	URL     string `json:"url"`
}

// Updates asks the project's releases page, a few times a day at most,
// whether a newer server exists. It only tells; it does not install.
type Updates struct {
	mu      sync.Mutex
	checked time.Time
	latest  *Release
}

func (u *Updates) Newer(ctx context.Context) *Release {
	if version == "dev" {
		return nil
	}
	u.mu.Lock()
	defer u.mu.Unlock()
	if time.Since(u.checked) < 6*time.Hour {
		return u.latest
	}
	u.checked = time.Now()

	ctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, releasesURL, nil)
	if err != nil {
		return u.latest
	}
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "smotor")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		return u.latest
	}
	defer res.Body.Close()
	var body struct {
		Tag string `json:"tag_name"`
		URL string `json:"html_url"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(res.Body).Decode(&body) != nil {
		return u.latest
	}
	// Release tags are build stamps (v2026.11.13-1530), which sort as text.
	u.latest = nil
	if tag := trimV(body.Tag); tag > trimV(version) {
		u.latest = &Release{Version: tag, URL: body.URL}
	}
	return u.latest
}

func trimV(tag string) string {
	if len(tag) > 0 && tag[0] == 'v' {
		return tag[1:]
	}
	return tag
}
