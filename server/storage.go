// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package main

import (
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"strings"

	g "github.com/anacrolix/generics"
	"github.com/anacrolix/torrent/metainfo"
	"github.com/anacrolix/torrent/storage"
)

// newStorage says how torrents lie on disk. Three things differ from the
// torrent library's defaults, each for a reason found the hard way:
//
//   - A file keeps its real name from the first byte, with no ".part" suffix
//     while it is incomplete. The cache cleaner looks files up by name; with
//     the suffix it never saw a file that was still downloading.
//   - On Windows every file is created sparse (see prepareFile there). A
//     player asks for the end of a film first; without this, Windows fills
//     everything before that point with zeros, gigabytes of them, and the
//     whole server stalls while it does.
//   - On Windows files are read and written the plain way, not memory-mapped:
//     a mapped file there cannot be cleaned up and is flushed to disk in full.
func newStorage(cacheDir string) storage.ClientImplCloser {
	adoptPartFiles(cacheDir)
	completion, err := storage.NewDefaultPieceCompletionForDir(cacheDir)
	if err != nil {
		log.Printf("piece completion database: %v; pieces will be re-checked after a restart", err)
		completion = storage.NewMapPieceCompletion()
	}
	return storage.NewFileOpts(storage.NewFileClientOpts{
		ClientBaseDir:   cacheDir,
		PieceCompletion: completion,
		UsePartFiles:    g.Some(false),
		DisableMmap:     plainFileIO,
		FilePathMaker: func(opts storage.FilePathMakerOpts) string {
			rel := relPath(opts.Info, opts.File)
			if full, ok := insideDir(cacheDir, rel); ok && opts.File.Length > 0 {
				if err := prepareFile(full); err != nil {
					log.Printf("prepare %s: %v", full, err)
				}
			}
			return rel
		},
	})
}

// relPath is where a torrent's file lies inside the cache: <torrent name>/<path
// in the torrent>, or just the name for a torrent of one file. Names come from
// the network and are made fit for this system's file names.
func relPath(info *metainfo.Info, file *metainfo.FileInfo) string {
	var parts []string
	if name := info.BestName(); name != metainfo.NoName {
		parts = append(parts, cleanName(name))
	}
	for _, part := range file.BestPath() {
		parts = append(parts, cleanName(part))
	}
	return filepath.Join(parts...)
}

// insideDir joins rel to dir and refuses a result that escapes dir.
func insideDir(dir, rel string) (string, bool) {
	path := filepath.Join(dir, rel)
	back, err := filepath.Rel(dir, path)
	if err != nil || back == "." || back == ".." || strings.HasPrefix(back, ".."+string(filepath.Separator)) {
		return "", false
	}
	return path, true
}

// adoptPartFiles renames what earlier versions left as "<name>.part".
func adoptPartFiles(cacheDir string) {
	filepath.WalkDir(cacheDir, func(path string, entry fs.DirEntry, err error) error {
		if err != nil || entry.IsDir() || !strings.HasSuffix(path, ".part") {
			return nil
		}
		final := strings.TrimSuffix(path, ".part")
		if _, err := os.Stat(final); err == nil {
			return nil // both exist: leave them for a human
		}
		if err := os.Rename(path, final); err != nil {
			log.Printf("adopt %s: %v", path, err)
		}
		return nil
	})
}
