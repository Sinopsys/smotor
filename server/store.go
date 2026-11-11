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
	return &Store{db: db}, nil
}

func (s *Store) Close() error { return s.db.Close() }

func (s *Store) SaveTorrent(id, magnet string) error {
	_, err := s.db.Exec(`INSERT INTO torrents (id, magnet, added_at) VALUES (?, ?, ?)
		ON CONFLICT(id) DO NOTHING`, id, magnet, time.Now().Unix())
	return err
}

func (s *Store) DeleteTorrent(id string) error {
	_, err := s.db.Exec(`DELETE FROM torrents WHERE id = ?`, id)
	return err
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
