//go:build !windows

package main

import (
	"io/fs"
	"syscall"
)

// diskSpace is the free and the total space of the volume that holds dir.
func diskSpace(dir string) (free, total int64) {
	var stat syscall.Statfs_t
	if err := syscall.Statfs(dir, &stat); err != nil {
		return 0, 0
	}
	return int64(stat.Bavail) * int64(stat.Bsize), int64(stat.Blocks) * int64(stat.Bsize)
}

// diskUsage is the space a file really takes. Torrent files are sparse: their
// length is the full size from the start, while only downloaded parts use blocks.
func diskUsage(info fs.FileInfo) int64 {
	if stat, ok := info.Sys().(*syscall.Stat_t); ok {
		return int64(stat.Blocks) * 512
	}
	return info.Size()
}
