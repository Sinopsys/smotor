package main

import (
	"log"
	"os"
	"os/exec"
	"strconv"
)

const canKeepAwake = true

// caffeinate ships with macOS and holds the system awake for as long as it
// runs; -w ties it to this process, so it cannot outlive a crash.
var caffeinate *exec.Cmd

func keepAwake(on bool) {
	if caffeinate != nil {
		caffeinate.Process.Kill()
		caffeinate.Wait()
		caffeinate = nil
	}
	if !on {
		return
	}
	cmd := exec.Command("caffeinate", "-i", "-w", strconv.Itoa(os.Getpid()))
	if err := cmd.Start(); err != nil {
		log.Printf("caffeinate: %v", err)
		return
	}
	caffeinate = cmd
}
