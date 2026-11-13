// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package main

import (
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"
)

// Guard keeps strangers away from a server that has no passwords. It is not
// a login: anybody on the same home network is still trusted. It closes the
// ways in that do not need to be on that network at all:
//
//   - a web page open in a browser on this computer, quietly sending requests
//     to the server (a forged request, or a domain re-pointed at a local
//     address);
//   - a machine outside the networks this computer is plugged into.
type Guard struct {
	// allowRemote lets addresses outside the local networks in; for a server
	// reached through a VPN. Set with SMOTOR_ALLOW_REMOTE=1.
	allowRemote bool
	hostname    string

	mu      sync.Mutex
	locals  []*net.IPNet
	readAt  time.Time
	refused map[string]time.Time // last time a refusal was logged, by reason
}

func NewGuard() *Guard {
	name, _ := os.Hostname()
	return &Guard{
		allowRemote: os.Getenv("SMOTOR_ALLOW_REMOTE") == "1",
		hostname:    strings.ToLower(name),
		refused:     map[string]time.Time{},
	}
}

func (g *Guard) Wrap(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if reason := g.refuse(r); reason != "" {
			g.note(reason)
			http.Error(w, "forbidden: "+reason, http.StatusForbidden)
			return
		}
		next.ServeHTTP(w, r)
	})
}

// refuse returns why the request is turned away, or "" when it may pass.
func (g *Guard) refuse(r *http.Request) string {
	if !g.allowRemote && !g.isLocal(r.RemoteAddr) {
		return "the request comes from outside this computer's networks"
	}
	// A browser tricked into resolving somebody's domain to this server still
	// says that domain in Host. The TV and people use an address or a local name.
	if !g.knownHost(r.Host) {
		return "the server was addressed by a name it does not go by"
	}
	// A page from another site may fire requests here but cannot hide where it
	// is from: the browser states it, and it will not match this server.
	if origin := r.Header.Get("Origin"); origin != "" {
		if parsed, err := url.Parse(origin); err != nil || !strings.EqualFold(parsed.Host, r.Host) {
			return "the request was sent by a page of another site"
		}
	}
	if site := r.Header.Get("Sec-Fetch-Site"); site == "cross-site" || site == "same-site" {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			return "the request was sent by a page of another site"
		}
	}
	return ""
}

func (g *Guard) knownHost(hostport string) bool {
	host := hostport
	if h, _, err := net.SplitHostPort(hostport); err == nil {
		host = h
	}
	host = strings.ToLower(strings.Trim(host, "[]"))
	if net.ParseIP(host) != nil || host == "localhost" || host == g.hostname {
		return true
	}
	// Names of the home network: smotor.local, laptop.lan and the like, and bare names.
	return !strings.Contains(host, ".") || strings.HasSuffix(host, ".local") || strings.HasSuffix(host, ".lan") || strings.HasSuffix(host, ".home.arpa")
}

// isLocal reports whether the address is this computer or on one of the
// networks it is plugged into right now.
func (g *Guard) isLocal(remote string) bool {
	host, _, err := net.SplitHostPort(remote)
	if err != nil {
		host = remote
	}
	ip := net.ParseIP(host)
	if ip == nil {
		return false
	}
	if ip.IsLoopback() || ip.IsLinkLocalUnicast() {
		return true
	}
	networks := g.networks()
	for _, network := range networks {
		if network.Contains(ip) {
			return true
		}
	}
	// When the system will not say which networks it is on, do not lock the
	// household out: home addresses are let in, the internet still is not.
	return len(networks) == 0 && ip.IsPrivate()
}

// networks lists the subnets of this computer's interfaces; re-read now and
// then, since a laptop changes networks.
func (g *Guard) networks() []*net.IPNet {
	g.mu.Lock()
	defer g.mu.Unlock()
	if time.Since(g.readAt) < 30*time.Second {
		return g.locals
	}
	g.readAt = time.Now()
	addrs, err := net.InterfaceAddrs()
	if err != nil {
		return g.locals
	}
	g.locals = g.locals[:0]
	for _, addr := range addrs {
		if network, ok := addr.(*net.IPNet); ok {
			g.locals = append(g.locals, network)
		}
	}
	return g.locals
}

// note logs a refusal, at most once a minute per reason.
func (g *Guard) note(reason string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if time.Since(g.refused[reason]) > time.Minute {
		g.refused[reason] = time.Now()
		log.Printf("refused a request: %s", reason)
	}
}
