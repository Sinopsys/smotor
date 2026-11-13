// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package main

import (
	"log"
	"sync"
	"time"
)

// When the computer is kept from going to sleep.
const (
	awakeOff     = "off"
	awakePlaying = "playing" // while a film is being streamed to a TV
	awakeAlways  = "always"  // for as long as the program runs
	awakeKey     = "awake"
)

// Awake keeps the computer from sleeping in the middle of a film. It only
// matters where the server shares a laptop with its owner; in a container
// there is nothing to keep awake and Supported is false.
type Awake struct {
	engine *Engine
	store  *Store

	mu   sync.Mutex
	mode string
	held bool // whether the system is being kept awake right now
}

// AwakeStatus is what the page shows.
type AwakeStatus struct {
	Supported bool   `json:"supported"`
	Mode      string `json:"mode"`
	Held      bool   `json:"held"`
}

func NewAwake(engine *Engine, store *Store) *Awake {
	mode, err := store.Setting(awakeKey)
	if err != nil {
		log.Printf("read sleep setting: %v", err)
	}
	if mode != awakeOff && mode != awakeAlways {
		mode = awakePlaying
	}
	return &Awake{engine: engine, store: store, mode: mode}
}

func (a *Awake) Status() AwakeStatus {
	a.mu.Lock()
	defer a.mu.Unlock()
	return AwakeStatus{Supported: canKeepAwake, Mode: a.mode, Held: a.held}
}

func (a *Awake) SetMode(mode string) error {
	a.mu.Lock()
	a.mode = mode
	a.mu.Unlock()
	a.apply()
	return a.store.SetSetting(awakeKey, mode)
}

// Run follows playback: a film starting or ending changes whether the
// computer may sleep within a few seconds.
func (a *Awake) Run() {
	if !canKeepAwake {
		return
	}
	for {
		a.apply()
		time.Sleep(5 * time.Second)
	}
}

func (a *Awake) apply() {
	if !canKeepAwake {
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	want := a.mode == awakeAlways || (a.mode == awakePlaying && a.engine.Streaming())
	if want == a.held {
		return
	}
	keepAwake(want)
	a.held = want
	if want {
		log.Print("keeping the computer awake")
	} else {
		log.Print("the computer may sleep again")
	}
}

// Release lets the computer sleep again; called on the way out.
func (a *Awake) Release() {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.held {
		keepAwake(false)
		a.held = false
	}
}
