package main

import "os"

// dropData deletes the file; the torrent client makes it anew when it is read again.
func dropData(path string) error { return os.Remove(path) }
