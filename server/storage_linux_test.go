package main

import (
	"os"
	"path/filepath"
	"testing"
)

// Dropping a file's data must free its space and leave the file in place at
// its full length, since the torrent client still has it open.
func TestDropDataFreesSpaceAndKeepsFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "film.mkv")
	const size = 8 << 20
	if err := os.WriteFile(path, make([]byte, size, size), 0o644); err != nil {
		t.Fatal(err)
	}
	// Zeros may be stored as a hole already; write something real.
	data := make([]byte, size)
	for i := range data {
		data[i] = byte(i%251) + 1
	}
	if err := os.WriteFile(path, data, 0o644); err != nil {
		t.Fatal(err)
	}
	before, _ := os.Stat(path)
	if used := diskUsage(path, before); used < size/2 {
		t.Skipf("the file system reports %d bytes used for an %d byte file; cannot measure", used, size)
	}

	if err := dropData(path); err != nil {
		t.Fatal(err)
	}
	after, err := os.Stat(path)
	if err != nil {
		t.Fatalf("the file is gone: %v", err)
	}
	if after.Size() != size {
		t.Errorf("length is %d, want %d", after.Size(), size)
	}
	if used := diskUsage(path, after); used != 0 {
		t.Errorf("%d bytes still on disk", used)
	}
}

func TestInsideDirRefusesEscapes(t *testing.T) {
	for rel, want := range map[string]bool{
		"Film/a.mkv":      true,
		"a.mkv":           true,
		"../a.mkv":        false,
		"Film/../../a":    false,
		".":               false,
		"Film/../b/c.mkv": true,
	} {
		if _, ok := insideDir("/data/cache", rel); ok != want {
			t.Errorf("insideDir(%q) = %v, want %v", rel, ok, want)
		}
	}
}
