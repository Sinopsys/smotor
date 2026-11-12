// smotor-server: streams files out of torrents over plain HTTP.
package main

import (
	"context"
	"flag"
	"log"
	"net/http"
	"os"
	"path/filepath"
)

func main() {
	listen := flag.String("listen", envOr("SMOTOR_LISTEN", ":8090"), "HTTP listen address")
	dataDir := flag.String("data", envOr("SMOTOR_DATA", "/data"), "directory for the database and the download cache")
	flag.Parse()

	cacheDir := filepath.Join(*dataDir, "cache")
	if err := os.MkdirAll(cacheDir, 0o755); err != nil {
		log.Fatalf("create cache dir: %v", err)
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
		if _, err := engine.Add(s.Magnet); err != nil {
			log.Printf("restore %s: %v", s.ID, err)
		}
	}
	log.Printf("restored %d torrent(s), listening on %s", len(saved), *listen)

	api := &API{engine: engine, store: store}
	if token := os.Getenv("TMDB_TOKEN"); token != "" {
		imageDir := filepath.Join(*dataDir, "images")
		if err := os.MkdirAll(imageDir, 0o755); err != nil {
			log.Fatalf("create image dir: %v", err)
		}
		api.catalog = NewCatalog(engine, store, NewTMDB(token), imageDir)
		go api.catalog.Run(context.Background())
	} else {
		log.Print("TMDB_TOKEN is not set: no posters or descriptions")
	}
	if err := http.ListenAndServe(*listen, api.Routes()); err != nil {
		log.Fatal(err)
	}
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}
