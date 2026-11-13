package main

import (
	"database/sql"
	"encoding/json"
	"errors"
	"strconv"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

// schemaVersion covers the cache tables only; bump it when Meta or MediaInfo change shape.
const schemaVersion = 3

// Store keeps what must survive a restart.
type Store struct{ db *sql.DB }

// SavedTorrent is how a torrent was added: by magnet link or as a .torrent file.
type SavedTorrent struct {
	ID       string
	Magnet   string
	Metainfo []byte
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
	// Databases created before .torrent upload existed lack this column.
	if _, err := db.Exec(`ALTER TABLE torrents ADD COLUMN metainfo BLOB`); err != nil && !strings.Contains(err.Error(), "duplicate column") {
		db.Close()
		return nil, err
	}
	// meta, seasons and probes are caches of what TMDB and ffprobe said. When their
	// shape changes they are dropped and rebuilt instead of migrated.
	var version int
	if err := db.QueryRow(`PRAGMA user_version`).Scan(&version); err != nil {
		db.Close()
		return nil, err
	}
	if version < schemaVersion {
		if _, err := db.Exec(`DROP TABLE IF EXISTS meta; DROP TABLE IF EXISTS probes; DROP TABLE IF EXISTS seasons; PRAGMA user_version = ` + strconv.Itoa(schemaVersion)); err != nil {
			db.Close()
			return nil, err
		}
	}
	// A row in meta means the lookup was done; found = 0 means it matched nothing.
	_, err = db.Exec(`
		CREATE TABLE IF NOT EXISTS meta (
			torrent_id TEXT PRIMARY KEY,
			found      INTEGER NOT NULL,
			data       TEXT NOT NULL DEFAULT ''
		);
		CREATE TABLE IF NOT EXISTS probes (
			torrent_id TEXT NOT NULL,
			file_index INTEGER NOT NULL,
			data       TEXT NOT NULL,
			PRIMARY KEY (torrent_id, file_index)
		);
		CREATE TABLE IF NOT EXISTS settings (
			key   TEXT PRIMARY KEY,
			value TEXT NOT NULL
		);
		CREATE TABLE IF NOT EXISTS seasons (
			tmdb_id INTEGER NOT NULL,
			season  INTEGER NOT NULL,
			data    TEXT NOT NULL,
			PRIMARY KEY (tmdb_id, season)
		)`)
	if err != nil {
		db.Close()
		return nil, err
	}
	return &Store{db: db}, nil
}

func (s *Store) Close() error { return s.db.Close() }

// SaveTorrent remembers a torrent across restarts. Exactly one of magnet and
// metainfo is expected to be set.
func (s *Store) SaveTorrent(id, magnet string, metainfo []byte) error {
	_, err := s.db.Exec(`INSERT INTO torrents (id, magnet, metainfo, added_at) VALUES (?, ?, ?, ?)
		ON CONFLICT(id) DO NOTHING`, id, magnet, metainfo, time.Now().Unix())
	return err
}

func (s *Store) DeleteTorrent(id string) error {
	for _, q := range []string{
		`DELETE FROM meta WHERE torrent_id = ?`,
		`DELETE FROM probes WHERE torrent_id = ?`,
		`DELETE FROM torrents WHERE id = ?`,
	} {
		if _, err := s.db.Exec(q, id); err != nil {
			return err
		}
	}
	return nil
}

// Meta returns the stored lookup result. known is false when no lookup was
// done yet; a nil Meta with known = true means the lookup matched nothing.
func (s *Store) Meta(id string) (meta *Meta, known bool, err error) {
	var found int
	var data string
	err = s.db.QueryRow(`SELECT found, data FROM meta WHERE torrent_id = ?`, id).Scan(&found, &data)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, false, nil
	}
	if err != nil {
		return nil, false, err
	}
	if found == 0 {
		return nil, true, nil
	}
	meta = &Meta{}
	if err := json.Unmarshal([]byte(data), meta); err != nil {
		return nil, false, err
	}
	return meta, true, nil
}

// SaveMeta records the result of a lookup; nil means nothing was found.
func (s *Store) SaveMeta(id string, m *Meta) error {
	if m == nil {
		_, err := s.db.Exec(`INSERT OR REPLACE INTO meta (torrent_id, found) VALUES (?, 0)`, id)
		return err
	}
	data, err := json.Marshal(m)
	if err != nil {
		return err
	}
	_, err = s.db.Exec(`INSERT OR REPLACE INTO meta (torrent_id, found, data) VALUES (?, 1, ?)`, id, string(data))
	return err
}

// AllMeta returns the found metadata keyed by torrent id.
func (s *Store) AllMeta() (map[string]*Meta, error) {
	rows, err := s.db.Query(`SELECT torrent_id, data FROM meta WHERE found = 1`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]*Meta{}
	for rows.Next() {
		var id, data string
		if err := rows.Scan(&id, &data); err != nil {
			return nil, err
		}
		m := &Meta{}
		if err := json.Unmarshal([]byte(data), m); err != nil {
			return nil, err
		}
		out[id] = m
	}
	return out, rows.Err()
}

// Probe returns the stored media info of a file, or nil when it was not probed yet.
func (s *Store) Probe(id string, file int) (*MediaInfo, error) {
	var data string
	err := s.db.QueryRow(`SELECT data FROM probes WHERE torrent_id = ? AND file_index = ?`, id, file).Scan(&data)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	info := &MediaInfo{}
	if err := json.Unmarshal([]byte(data), info); err != nil {
		return nil, err
	}
	return info, nil
}

func (s *Store) SaveProbe(id string, file int, info *MediaInfo) error {
	data, err := json.Marshal(info)
	if err != nil {
		return err
	}
	_, err = s.db.Exec(`INSERT OR REPLACE INTO probes (torrent_id, file_index, data) VALUES (?, ?, ?)`, id, file, string(data))
	return err
}

func (s *Store) Torrents() ([]SavedTorrent, error) {
	rows, err := s.db.Query(`SELECT id, magnet, metainfo FROM torrents ORDER BY added_at`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []SavedTorrent
	for rows.Next() {
		var t SavedTorrent
		if err := rows.Scan(&t.ID, &t.Magnet, &t.Metainfo); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}

// Season returns the stored episode list of a season. known is false when it
// was never fetched; an empty list with known = true means TMDB has no such season.
func (s *Store) Season(tmdbID, season int) (episodes []EpisodeMeta, known bool, err error) {
	var data string
	err = s.db.QueryRow(`SELECT data FROM seasons WHERE tmdb_id = ? AND season = ?`, tmdbID, season).Scan(&data)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, false, nil
	}
	if err != nil {
		return nil, false, err
	}
	if err := json.Unmarshal([]byte(data), &episodes); err != nil {
		return nil, false, err
	}
	return episodes, true, nil
}

func (s *Store) SaveSeason(tmdbID, season int, episodes []EpisodeMeta) error {
	if episodes == nil {
		episodes = []EpisodeMeta{}
	}
	data, err := json.Marshal(episodes)
	if err != nil {
		return err
	}
	_, err = s.db.Exec(`INSERT OR REPLACE INTO seasons (tmdb_id, season, data) VALUES (?, ?, ?)`, tmdbID, season, string(data))
	return err
}

// AddedAt returns when each torrent was added, as Unix seconds.
func (s *Store) AddedAt() (map[string]int64, error) {
	rows, err := s.db.Query(`SELECT id, added_at FROM torrents`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]int64{}
	for rows.Next() {
		var id string
		var at int64
		if err := rows.Scan(&id, &at); err != nil {
			return nil, err
		}
		out[id] = at
	}
	return out, rows.Err()
}

// Setting returns a stored value, or "" when it was never set.
func (s *Store) Setting(key string) (string, error) {
	var value string
	err := s.db.QueryRow(`SELECT value FROM settings WHERE key = ?`, key).Scan(&value)
	if errors.Is(err, sql.ErrNoRows) {
		return "", nil
	}
	return value, err
}

func (s *Store) SetSetting(key, value string) error {
	_, err := s.db.Exec(`INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)`, key, value)
	return err
}
