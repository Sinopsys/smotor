package main

import (
	"io/fs"
	"syscall"
	"unsafe"
)

// diskSpace is the free and the total space of the volume that holds dir.
func diskSpace(dir string) (free, total int64) {
	path, err := syscall.UTF16PtrFromString(dir)
	if err != nil {
		return 0, 0
	}
	var available, size, totalFree uint64
	ok, _, _ := kernel32.NewProc("GetDiskFreeSpaceExW").Call(
		uintptr(unsafe.Pointer(path)),
		uintptr(unsafe.Pointer(&available)), uintptr(unsafe.Pointer(&size)), uintptr(unsafe.Pointer(&totalFree)))
	if ok == 0 {
		return 0, 0
	}
	return int64(available), int64(size)
}

// diskUsage is the space a file takes. NTFS reserves a torrent's file in full
// as soon as its last piece is written, so the length is the honest answer.
func diskUsage(info fs.FileInfo) int64 { return info.Size() }
