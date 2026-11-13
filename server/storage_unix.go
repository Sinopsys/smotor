//go:build !windows

package main

import (
	"io/fs"
	"os"
	"syscall"
)

// Memory-mapped files are the torrent library's default and work well here.
const plainFileIO = false

// Files are sparse without being asked.
func prepareFile(string) error { return nil }

func removeAll(path string) error { return os.RemoveAll(path) }

// Any name a torrent can carry is a valid file name here.
func cleanName(name string) string { return name }

// diskUsage is the space a file really takes. Torrent files are sparse: their
// length is the full size from the start, while only downloaded parts use blocks.
func diskUsage(_ string, info fs.FileInfo) int64 {
	if stat, ok := info.Sys().(*syscall.Stat_t); ok {
		return int64(stat.Blocks) * 512
	}
	return info.Size()
}
