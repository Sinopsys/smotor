package main

// trayActions is what the tray icon can do.
type trayActions struct {
	open       func()
	awake      func() bool // whether the computer is kept awake during films
	setAwake   func(bool)
	beforeQuit func()
}
