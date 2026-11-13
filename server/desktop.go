// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package main

import (
	"bufio"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"
)

// desktop is true when the server runs as a program on somebody's own
// computer rather than in a container: it then opens its page in the browser,
// keeps its files in the user's profile and can hold the computer awake.
var desktop = runtime.GOOS == "windows" || runtime.GOOS == "darwin" || os.Getenv("SMOTOR_DESKTOP") == "1"

// programDir is where the executable lives; helpers shipped with it are next to it.
func programDir() string {
	exe, err := os.Executable()
	if err != nil {
		return "."
	}
	if real, err := filepath.EvalSymlinks(exe); err == nil {
		exe = real
	}
	return filepath.Dir(exe)
}

// defaultDataDir is /data in a container and a folder in the user's profile on a desktop.
func defaultDataDir() string {
	if !desktop {
		return "/data"
	}
	if dir, err := os.UserConfigDir(); err == nil {
		return filepath.Join(dir, "smotor")
	}
	return filepath.Join(programDir(), "data")
}

// loadEnvFile reads the catalogue keys of a desktop copy from smotor.env:
// KEY=value lines. The file may lie next to the program, which is how a copy
// is handed over with its keys inside, or in the data folder, where it
// survives replacing the program with a newer one. Variables already set win.
//
// "smotor.env.txt" is read as well: Windows hides extensions and Notepad adds
// ".txt" on its own, so that is what a file made by hand is really called.
func loadEnvFile() {
	dirs := []string{programDir()}
	if desktop {
		dirs = append(dirs, defaultDataDir())
	}
	for _, dir := range dirs {
		for _, name := range []string{"smotor.env", "smotor.env.txt"} {
			loadEnv(filepath.Join(dir, name))
		}
	}
}

func loadEnv(path string) {
	file, err := os.Open(path)
	if err != nil {
		return
	}
	defer file.Close()
	lines := bufio.NewScanner(file)
	for lines.Scan() {
		// Notepad may start the file with an invisible byte-order mark.
		line := strings.TrimSpace(strings.TrimPrefix(lines.Text(), "\ufeff"))
		key, value, ok := strings.Cut(line, "=")
		key = strings.TrimSpace(key)
		if !ok || key == "" || strings.HasPrefix(key, "#") {
			continue
		}
		if _, set := os.LookupEnv(key); !set {
			os.Setenv(key, strings.Trim(strings.TrimSpace(value), "\"'"))
		}
	}
}

// logToFile sends the log to the data directory: a program started by a
// double click has no terminal to print to.
func logToFile(dataDir string) {
	path := filepath.Join(dataDir, "smotor.log")
	// One previous log is kept: the run that went wrong is usually not the current one.
	os.Rename(path, filepath.Join(dataDir, "smotor.previous.log"))
	file, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
	if err != nil {
		return
	}
	log.SetOutput(fileFirst{file})
}

// fileFirst writes the log to its file and then, as a courtesy, to the
// terminal. A program without a console window has no terminal, and writing
// there fails; that must not cost the line in the file (it once did: the
// first Windows build left an empty log).
type fileFirst struct{ file *os.File }

func (w fileFirst) Write(line []byte) (int, error) {
	n, err := w.file.Write(line)
	os.Stderr.Write(line)
	return n, err
}

// alreadyRunning reports whether a smotor server answers at url: a second
// double click should show the page of the first copy, not fail on a busy port.
func alreadyRunning(url string) bool {
	client := http.Client{Timeout: 2 * time.Second}
	res, err := client.Get(url + "/api/status")
	if err != nil {
		return false
	}
	res.Body.Close()
	return res.StatusCode == http.StatusOK
}

func openBrowser(url string) {
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "windows":
		cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", url)
	case "darwin":
		cmd = exec.Command("open", url)
	default:
		cmd = exec.Command("xdg-open", url)
	}
	if err := cmd.Start(); err != nil {
		log.Printf("open the browser: %v", err)
	}
}

// ffprobePath prefers the copy shipped next to the program over one on PATH.
func ffprobePath() string {
	name := "ffprobe"
	if runtime.GOOS == "windows" {
		name += ".exe"
	}
	if bundled := filepath.Join(programDir(), name); fileExists(bundled) {
		return bundled
	}
	return name
}

func fileExists(path string) bool {
	info, err := os.Stat(path)
	return err == nil && !info.IsDir()
}
