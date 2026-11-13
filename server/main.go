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

	api := &API{engine: engine, store: store, selfURL: loopbackURL(*listen)}
	if token := os.Getenv("TMDB_TOKEN"); token != "" {
		imageDir := filepath.Join(*dataDir, "images")
		if err := os.MkdirAll(imageDir, 0o755); err != nil {
			log.Fatalf("create image dir: %v", err)
		}
		var omdb *OMDb
		if key := os.Getenv("OMDB_KEY"); key != "" {
			omdb = NewOMDb(key)
		} else {
			log.Print("OMDB_KEY is not set: no IMDb or Rotten Tomatoes ratings")
		}
		api.catalog = NewCatalog(engine, store, NewTMDB(token), omdb, imageDir)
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
