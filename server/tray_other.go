//go:build !windows

package main

// runWithTray runs the server. Only Windows has a tray icon so far; elsewhere
// the page in the browser is the whole interface.
func runWithTray(serve func(), _ trayActions) { serve() }
