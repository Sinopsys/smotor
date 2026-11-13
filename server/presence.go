package main

import (
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

// clientHeader is how the TV app names itself: "tv/<build name>".
const clientHeader = "X-Smotor-Client"

// A TV app asks the server something every few seconds; one that has been
// silent this long is switched off or out of reach.
const presenceWindow = 20 * time.Second

// Presence remembers which TV apps are talking to the server.
type Presence struct {
	mu  sync.Mutex
	tvs map[string]tvSeen // by address
}

type tvSeen struct {
	version string
	at      time.Time
}

// TVStatus is one connected TV as the page shows it.
type TVStatus struct {
	Address string `json:"address"`
	Version string `json:"version"`
}

func NewPresence() *Presence { return &Presence{tvs: map[string]tvSeen{}} }

// Watch notes every request that comes from a TV app.
func (p *Presence) Watch(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if client := r.Header.Get(clientHeader); strings.HasPrefix(client, "tv/") {
			host, _, err := net.SplitHostPort(r.RemoteAddr)
			if err != nil {
				host = r.RemoteAddr
			}
			p.mu.Lock()
			p.tvs[host] = tvSeen{version: strings.TrimPrefix(client, "tv/"), at: time.Now()}
			p.mu.Unlock()
		}
		next.ServeHTTP(w, r)
	})
}

// Connected lists the TVs heard from recently and forgets the rest.
func (p *Presence) Connected() []TVStatus {
	p.mu.Lock()
	defer p.mu.Unlock()
	out := []TVStatus{}
	for address, seen := range p.tvs {
		if time.Since(seen.at) > presenceWindow {
			delete(p.tvs, address)
			continue
		}
		out = append(out, TVStatus{Address: address, Version: seen.version})
	}
	return out
}
