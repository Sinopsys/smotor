package main

import (
	"database/sql"
	"time"

	_ "modernc.org/sqlite"
)

// Store keeps what must survive a restart.
type Store struct{ db *sql.DB }

type SavedTorrent struct {
	ID     string
	Magnet string
}

func OpenStore(path string) (*Store, error) {
	db, err := sql.Open("sqlite", path+"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)")
	if err != nil {
		return nil, err
	}
	_, err = db.Exec(`CREATE TABLE IF NOT EXISTS torrents (
		id       TEXT PRIMARY KEY,
		magnet   TEXT NOT NULL,
		added_at INTEGER NOT NULL
	)`)
	if err != nil {
		db.Close()
		return nil, err
	}
	// state is "found" or "missing"; a missing row means "not looked up yet".
	_, err = db.Exec(`CREATE TABLE IF NOT EXISTS meta (
		torrent_id TEXT PRIMARY KEY,
		found      INTEGER NOT NULL,
		title      TEXT NOT NULL DEFAULT '',
		year       INTEGER NOT NULL DEFAULT 0,
		overview   TEXT NOT NULL DEFAULT '',
		poster     TEXT NOT NULL DEFAULT '',
		backdrop   TEXT NOT NULL DEFAULT '',
		rating     REAL NOT NULL DEFAULT 0
	)`)
	if err != nil {
		db.Close()
		return nil, err
	}
	return &Store{db: db}, nil
}

func (s *Store) Close() error { return s.db.Close() }

func (s *Store) SaveTorrent(id, magnet string) error {
	_, err := s.db.Exec(`INSERT INTO torrents (id, magnet, added_at) VALUES (?, ?, ?)
		ON CONFLICT(id) DO NOTHING`, id, magnet, time.Now().Unix())
	return err
}

func (s *Store) DeleteTorrent(id string) error {
	if _, err := s.db.Exec(`DELETE FROM meta WHERE torrent_id = ?`, id); err != nil {
		return err
	}
	_, err := s.db.Exec(`DELETE FROM torrents WHERE id = ?`, id)
	return err
}

// HasMeta reports whether a lookup was already done for the torrent, whether
// or not it found anything.
func (s *Store) HasMeta(id string) (bool, error) {
	var n int
	err := s.db.QueryRow(`SELECT COUNT(*) FROM meta WHERE torrent_id = ?`, id).Scan(&n)
	return n > 0, err
}

// SaveMeta records the result of a lookup; nil means nothing was found.
func (s *Store) SaveMeta(id string, m *Meta) error {
	if m == nil {
		_, err := s.db.Exec(`INSERT OR REPLACE INTO meta (torrent_id, found) VALUES (?, 0)`, id)
		return err
	}
	_, err := s.db.Exec(`INSERT OR REPLACE INTO meta
		(torrent_id, found, title, year, overview, poster, backdrop, rating) VALUES (?, 1, ?, ?, ?, ?, ?, ?)`,
		id, m.Title, m.Year, m.Overview, m.Poster, m.Backdrop, m.Rating)
	return err
}

// AllMeta returns the found metadata keyed by torrent id.
func (s *Store) AllMeta() (map[string]*Meta, error) {
	rows, err := s.db.Query(`SELECT torrent_id, title, year, overview, poster, backdrop, rating FROM meta WHERE found = 1`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]*Meta{}
	for rows.Next() {
		var id string
		m := &Meta{}
		if err := rows.Scan(&id, &m.Title, &m.Year, &m.Overview, &m.Poster, &m.Backdrop, &m.Rating); err != nil {
			return nil, err
		}
		out[id] = m
	}
	return out, rows.Err()
}

func (s *Store) Torrents() ([]SavedTorrent, error) {
	rows, err := s.db.Query(`SELECT id, magnet FROM torrents ORDER BY added_at`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []SavedTorrent
	for rows.Next() {
		var t SavedTorrent
		if err := rows.Scan(&t.ID, &t.Magnet); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}
