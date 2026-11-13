package main

import (
	"runtime"
	"syscall"
)

const canKeepAwake = true

var kernel32 = syscall.NewLazyDLL("kernel32.dll")

// Windows remembers the request per thread and drops it when the thread
// ends, so one thread is set aside to hold it.
var awakeRequests = make(chan bool)

func init() {
	go func() {
		runtime.LockOSThread()
		setState := kernel32.NewProc("SetThreadExecutionState")
		const (
			esContinuous     = 0x80000000
			esSystemRequired = 0x00000001
		)
		for on := range awakeRequests {
			flags := uintptr(esContinuous)
			if on {
				flags |= esSystemRequired
			}
			setState.Call(flags)
		}
	}()
}

func keepAwake(on bool) { awakeRequests <- on }
