// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

// smotor-server: streams files out of torrents over plain HTTP.
package main

import (
	"context"
	"flag"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
)

func main() {
	loadEnvFile()
	listen := flag.String("listen", envOr("SMOTOR_LISTEN", ":8090"), "HTTP listen address")
	dataDir := flag.String("data", envOr("SMOTOR_DATA", defaultDataDir()), "directory for the database and the download cache")
	flag.Parse()

	selfURL := loopbackURL(*listen)
	if desktop && alreadyRunning(selfURL) {
		openBrowser(selfURL)
		return
	}

	cacheDir := filepath.Join(*dataDir, "cache")
	imageDir := filepath.Join(*dataDir, "images")
	for _, dir := range []string{cacheDir, imageDir, filepath.Join(*dataDir, "app")} {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			log.Fatalf("create %s: %v", dir, err)
		}
	}

	if desktop {
		logToFile(*dataDir)
	}

	store, err := OpenStore(filepath.Join(*dataDir, "smotor.db"))
	if err != nil {
		log.Fatalf("open database: %v", err)
	}
	defer store.Close()

	engine, err := NewEngine(cacheDir)
	if err != nil {
		log.Fatalf("start torrent engine: %v", err)
	}
	defer engine.Close()

	// Bring back everything that was added before the restart.
	saved, err := store.Torrents()
	if err != nil {
		log.Fatalf("load saved torrents: %v", err)
	}
	for _, s := range saved {
		var err error
		if len(s.Metainfo) > 0 {
			_, err = engine.AddMetainfo(s.Metainfo)
		} else {
			_, err = engine.Add(s.Magnet)
		}
		if err != nil {
			log.Printf("restore %s: %v", s.ID, err)
		}
	}
	log.Printf("restored %d torrent(s), listening on %s", len(saved), *listen)

	cleaner := &Cleaner{
		engine:      engine,
		store:       store,
		limit:       cacheLimitFromEnv(),
		keepWatched: os.Getenv("SMOTOR_KEEP_WATCHED") == "1",
	}
	go cleaner.Run(make(chan struct{}))

	api := &API{
		engine:    engine,
		store:     store,
		cleaner:   cleaner,
		discovery: NewDiscovery(imageDir),
		dataDir:   *dataDir,
		selfURL:   selfURL,
		awake:     NewAwake(engine, store),
		presence:  NewPresence(),
		updates:   &Updates{},
	}
	go api.awake.Run()
	if token := os.Getenv("TMDB_TOKEN"); token != "" {
		var omdb *OMDb
		if key := os.Getenv("OMDB_KEY"); key != "" {
			omdb = NewOMDb(key)
		} else {
			log.Print("OMDB_KEY is not set: no IMDb or Rotten Tomatoes ratings")
		}
		api.tmdb = NewTMDB(token)
		api.catalog = NewCatalog(engine, store, api.tmdb, omdb, imageDir)
		go api.catalog.Run(context.Background())
	} else {
		log.Print("TMDB_TOKEN is not set: no posters or descriptions")
	}

	go answerDiscovery(*listen)

	serve := func() {
		if err := http.ListenAndServe(*listen, api.Routes()); err != nil {
			log.Fatal(err)
		}
	}
	if !desktop {
		serve()
		return
	}
	shutDown := func() {
		api.awake.Release()
		store.Close()
	}
	api.quit = func() {
		shutDown()
		os.Exit(0)
	}
	openBrowser(selfURL)
	runWithTray(serve, trayActions{
		open:  func() { openBrowser(selfURL) },
		awake: func() bool { return api.awake.Status().Mode != awakeOff },
		setAwake: func(on bool) {
			mode := awakeOff
			if on {
				mode = awakePlaying
			}
			api.awake.SetMode(mode)
		},
		beforeQuit: shutDown,
	})
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

// loopbackURL is the address of this server as seen from inside its own container.
func loopbackURL(listen string) string {
	host, port, err := net.SplitHostPort(listen)
	if err != nil {
		return "http://127.0.0.1:8090"
	}
	if host == "" || host == "0.0.0.0" || host == "::" {
		host = "127.0.0.1"
	}
	return "http://" + net.JoinHostPort(host, port)
}

// The TV finds the server by shouting discoveryQuestion on the LAN; the
// answer names the HTTP port, and the packet's source gives the address.
const (
	discoveryQuestion = "smotor?"
	discoveryAnswer   = "smotor:"
)

// answerDiscovery replies to LAN broadcasts on the same port number as HTTP.
func answerDiscovery(listen string) {
	_, port, err := net.SplitHostPort(listen)
	if err != nil {
		log.Printf("discovery is off: bad listen address %q", listen)
		return
	}
	conn, err := net.ListenPacket("udp4", ":"+port)
	if err != nil {
		log.Printf("discovery is off: %v", err)
		return
	}
	defer conn.Close()
	buffer := make([]byte, 64)
	for {
		n, from, err := conn.ReadFrom(buffer)
		if err != nil {
			log.Printf("discovery stopped: %v", err)
			return
		}
		if string(buffer[:n]) == discoveryQuestion {
			if _, err := conn.WriteTo([]byte(discoveryAnswer+port), from); err != nil {
				log.Printf("answer discovery from %s: %v", from, err)
			}
		}
	}
}
