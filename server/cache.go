package main

import (
	"io/fs"
	"log"
	"os"
	"sort"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// Cleaner keeps the download cache from growing without bound: it deletes
// files the viewer has finished, and, when the cache is over its limit, the
// files that were watched longest ago.
type Cleaner struct {
	engine *Engine
	store  *Store
	// limit is the most the cache may hold, in bytes; 0 means no limit.
	limit int64
	// keepWatched turns off deleting a file once it has been watched to the end.
	keepWatched bool
}

// A file is left alone for a while after it was watched: the player may still
// be open on it, or the viewer may want to step back.
const watchedGrace = 10 * time.Minute

func (c *Cleaner) Run(stop <-chan struct{}) {
	tick := time.NewTicker(time.Minute)
	defer tick.Stop()
	for {
		select {
		case <-stop:
			return
		case <-tick.C:
			c.pass()
		}
	}
}

func (c *Cleaner) pass() {
	watch, err := c.store.Watch()
	if err != nil {
		log.Printf("cache cleanup: read watch history: %v", err)
		return
	}
	files := c.engine.CachedFiles()
	now := time.Now()

	var kept []CachedFile
	var total int64
	for _, f := range files {
		entry, seen := watch[fileKey(f.TorrentID, f.Index)]
		watchedAt := time.UnixMilli(entry.WatchedAt)
		if !c.keepWatched && seen && entry.Finished && now.Sub(watchedAt) > watchedGrace {
			if c.drop(f, "watched to the end") {
				continue
			}
		}
		kept = append(kept, f)
		total += f.Bytes
	}
	if c.limit <= 0 || total <= c.limit {
		return
	}

	// Over the limit: give up what was touched longest ago, whether by
	// watching or by downloading.
	lastUse := func(f CachedFile) time.Time {
		if entry, ok := watch[fileKey(f.TorrentID, f.Index)]; ok && entry.WatchedAt > f.ModTime.UnixMilli() {
			return time.UnixMilli(entry.WatchedAt)
		}
		return f.ModTime
	}
	sort.Slice(kept, func(i, j int) bool { return lastUse(kept[i]).Before(lastUse(kept[j])) })
	for _, f := range kept {
		if total <= c.limit {
			break
		}
		if c.drop(f, "cache over its limit") {
			total -= f.Bytes
		}
	}
}

func (c *Cleaner) drop(f CachedFile, reason string) bool {
	err := c.engine.DropFileData(f.TorrentID, f.Index)
	if err != nil {
		if err != ErrInUse {
			log.Printf("cache cleanup: drop %s/%d: %v", f.TorrentID, f.Index, err)
		}
		return false
	}
	log.Printf("cache cleanup: freed %d MB of %s/%d (%s)", f.Bytes>>20, f.TorrentID, f.Index, reason)
	return true
}

// DiskStatus is what the admin page shows about storage.
type DiskStatus struct {
	CacheBytes int64 `json:"cacheBytes"`
	LimitBytes int64 `json:"limitBytes"` // 0 when there is no limit
	FreeBytes  int64 `json:"freeBytes"`  // free on the volume that holds the cache
	TotalBytes int64 `json:"totalBytes"`
	Files      int   `json:"files"`
}

func (c *Cleaner) Status(dataDir string) DiskStatus {
	status := DiskStatus{LimitBytes: c.limit}
	for _, f := range c.engine.CachedFiles() {
		status.CacheBytes += f.Bytes
		status.Files++
	}
	var fsStat syscall.Statfs_t
	if err := syscall.Statfs(dataDir, &fsStat); err == nil {
		status.FreeBytes = int64(fsStat.Bavail) * int64(fsStat.Bsize)
		status.TotalBytes = int64(fsStat.Blocks) * int64(fsStat.Bsize)
	}
	return status
}

// diskUsage is the space a file really takes. Torrent files are sparse: their
// length is the full size from the start, while only downloaded parts use blocks.
func diskUsage(info fs.FileInfo) int64 {
	if stat, ok := info.Sys().(*syscall.Stat_t); ok {
		return stat.Blocks * 512
	}
	return info.Size()
}

// cacheLimitFromEnv reads SMOTOR_CACHE_LIMIT_GB; unset means 50 GB, 0 means no limit.
func cacheLimitFromEnv() int64 {
	value := strings.TrimSpace(os.Getenv("SMOTOR_CACHE_LIMIT_GB"))
	if value == "" {
		return 50 << 30
	}
	gb, err := strconv.ParseFloat(value, 64)
	if err != nil || gb < 0 {
		log.Printf("SMOTOR_CACHE_LIMIT_GB=%q is not a number of gigabytes; using 50", value)
		return 50 << 30
	}
	return int64(gb * (1 << 30))
}
