package main

import (
	"os/exec"
	"syscall"
)

// hideWindow keeps a helper program from flashing a console window: started
// by a program that has no console, Windows would give it one of its own.
func hideWindow(cmd *exec.Cmd) {
	const createNoWindow = 0x08000000
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: createNoWindow}
}
