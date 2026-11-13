package main

import (
	"os"
	"path/filepath"
	"testing"
)

// A keys file made in Notepad: a byte-order mark, Windows line ends, spaces
// around "=" and quotes must all be forgiven.
func TestLoadEnvForgivesNotepad(t *testing.T) {
	path := filepath.Join(t.TempDir(), "smotor.env.txt")
	content := "\ufeffSMOTOR_TEST_TOKEN = \"abc123\"\r\n# a comment\r\n\r\nSMOTOR_TEST_KEY=xyz \r\nSMOTOR_TEST_SET=from-file\r\n"
	if err := os.WriteFile(path, []byte(content), 0o644); err != nil {
		t.Fatal(err)
	}
	t.Setenv("SMOTOR_TEST_SET", "from-environment")
	for _, name := range []string{"SMOTOR_TEST_TOKEN", "SMOTOR_TEST_KEY"} {
		os.Unsetenv(name)
		t.Cleanup(func() { os.Unsetenv(name) })
	}

	loadEnv(path)

	for name, want := range map[string]string{
		"SMOTOR_TEST_TOKEN": "abc123",
		"SMOTOR_TEST_KEY":   "xyz",
		"SMOTOR_TEST_SET":   "from-environment", // what is already set wins
	} {
		if got := os.Getenv(name); got != want {
			t.Errorf("%s = %q, want %q", name, got, want)
		}
	}
}
