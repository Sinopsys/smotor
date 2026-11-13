package main

import (
	"os"

	"golang.org/x/sys/unix"
)

// dropData gives a file's space back while keeping the file, so that what the
// torrent client has open stays valid. Where the file system cannot punch
// holes the file is deleted instead.
func dropData(path string) error {
	file, err := os.OpenFile(path, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		return err
	}
	if err := unix.Fallocate(int(file.Fd()), unix.FALLOC_FL_PUNCH_HOLE|unix.FALLOC_FL_KEEP_SIZE, 0, info.Size()); err != nil {
		return os.Remove(path)
	}
	return nil
}
