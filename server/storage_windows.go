package main

import (
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

const plainFileIO = true

const (
	fsctlSetSparse   = 0x000900C4
	fsctlSetZeroData = 0x000980C8
)

// prepareFile creates the file empty and marks it sparse before the torrent
// client first writes to it. Marked so, a write far into the file costs only
// that write; unmarked, NTFS first writes zeros over everything before it.
func prepareFile(path string) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	file, err := os.OpenFile(path, os.O_RDWR|os.O_CREATE, 0o644)
	if err != nil {
		return err
	}
	defer file.Close()
	var returned uint32
	return syscall.DeviceIoControl(syscall.Handle(file.Fd()), fsctlSetSparse, nil, 0, nil, 0, &returned, nil)
}

// dropData gives a file's space back while keeping the file: the torrent
// client holds it open, and Windows does not delete open files.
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
	zero := struct{ offset, beyond int64 }{0, info.Size()}
	var returned uint32
	return syscall.DeviceIoControl(syscall.Handle(file.Fd()), fsctlSetZeroData,
		(*byte)(unsafe.Pointer(&zero)), uint32(unsafe.Sizeof(zero)), nil, 0, &returned, nil)
}

// removeAll deletes a torrent's folder. The client lets go of its files a
// moment after the torrent is dropped; until then Windows refuses.
func removeAll(path string) error {
	var err error
	for attempt := 0; attempt < 20; attempt++ {
		if err = os.RemoveAll(path); err == nil {
			return nil
		}
		time.Sleep(250 * time.Millisecond)
	}
	return err
}

// diskUsage is the space a file really takes: a sparse file's length says
// how big it will become, not how much of it is on disk.
func diskUsage(path string, info fs.FileInfo) int64 {
	name, err := syscall.UTF16PtrFromString(path)
	if err != nil {
		return info.Size()
	}
	var high uint32
	low, _, callErr := kernel32.NewProc("GetCompressedFileSizeW").Call(uintptr(unsafe.Pointer(name)), uintptr(unsafe.Pointer(&high)))
	if uint32(low) == 0xFFFFFFFF && callErr != syscall.Errno(0) {
		return info.Size()
	}
	return int64(high)<<32 | int64(uint32(low))
}

// cleanName makes a name from a torrent fit for Windows, which forbids
// several characters that are ordinary elsewhere, names ending in a dot or a
// space, and a handful of reserved words.
func cleanName(name string) string {
	name = strings.Map(func(r rune) rune {
		if r < 32 || strings.ContainsRune(`<>:"/\|?*`, r) {
			return '_'
		}
		return r
	}, name)
	name = strings.TrimRight(name, ". ")
	base := strings.ToUpper(name)
	if dot := strings.IndexByte(base, '.'); dot >= 0 {
		base = base[:dot]
	}
	if name == "" {
		return "_"
	}
	switch base {
	case "CON", "PRN", "AUX", "NUL",
		"COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
		"LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9":
		name = "_" + name
	}
	return name
}
