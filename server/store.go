// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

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

// schemaVersion covers the cache tables only; bump it when Meta, EpisodeMeta
// or MediaInfo change shape.
const schemaVersion = 4

// Store keeps what must survive a restart. Some tables hold what the viewer
// did (torrents, watch, lists, settings); the rest cache what TMDB and ffprobe
// said and can be rebuilt at any time.
type Store struct{ db *sql.DB }

// SavedTorrent is how a torrent was added: by magnet link or as a .torrent file.
type SavedTorrent struct {
	ID       string
	Magnet   string
	Metainfo []byte
}

// TorrentRecord is what the viewer decided about a torrent.
type TorrentRecord struct {
	AddedAt   int64  // Unix seconds
	Title     string // custom name; "" keeps the catalogue's
	MatchID   int    // TMDB id picked by hand; 0 lets the name decide
	MatchType string // "movie" or "tv", with MatchID
	Origin    string // where it came from, e.g. "ia:<identifier>"; "" for magnets and uploads
	Query     string // what to search the catalogue for instead of the torrent's name
}

// WatchEntry is where the viewer stopped in one file.
type WatchEntry struct {
	PositionMs int64 `json:"positionMs"`
	DurationMs int64 `json:"durationMs"`
	WatchedAt  int64 `json:"watchedAt"` // Unix milliseconds
	Finished   bool  `json:"finished"`
}

func OpenStore(path string) (*Store, error) {
	db, err := sql.Open("sqlite", path+"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)")
	if err != nil {
		return nil, err
	}
	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		db.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) migrate() error {
	_, err := s.db.Exec(`
		CREATE TABLE IF NOT EXISTS torrents (
			id       TEXT PRIMARY KEY,
			magnet   TEXT NOT NULL,
			added_at INTEGER NOT NULL
		);
		CREATE TABLE IF NOT EXISTS settings (
			key   TEXT PRIMARY KEY,
			value TEXT NOT NULL
		);
		CREATE TABLE IF NOT EXISTS watch (
			key         TEXT PRIMARY KEY, -- "<torrent id>/<file index>"
			position_ms INTEGER NOT NULL,
			duration_ms INTEGER NOT NULL,
			watched_at  INTEGER NOT NULL,
			finished    INTEGER NOT NULL
		);
		CREATE TABLE IF NOT EXISTS lists (
			title_id TEXT NOT NULL,
			list     TEXT NOT NULL, -- "favorite" or "later"
			added_at INTEGER NOT NULL,
			PRIMARY KEY (title_id, list)
		)`)
	if err != nil {
		return err
	}
	// Columns that older databases lack.
	for _, column := range []string{
		`metainfo BLOB`,
		`title TEXT NOT NULL DEFAULT ''`,
		`match_id INTEGER NOT NULL DEFAULT 0`,
		`match_type TEXT NOT NULL DEFAULT ''`,
		`origin TEXT NOT NULL DEFAULT ''`,
		`query TEXT NOT NULL DEFAULT ''`,
	} {
		if _, err := s.db.Exec(`ALTER TABLE torrents ADD COLUMN ` + column); err != nil && !strings.Contains(err.Error(), "duplicate column") {
			return err
		}
	}

	// Caches are dropped and rebuilt when their shape changes, not migrated.
	var version int
	if err := s.db.QueryRow(`PRAGMA user_version`).Scan(&version); err != nil {
		return err
	}
	if version < schemaVersion {
		_, err := s.db.Exec(`DROP TABLE IF EXISTS meta; DROP TABLE IF EXISTS probes; DROP TABLE IF EXISTS seasons;
			PRAGMA user_version = ` + strconv.Itoa(schemaVersion))
		if err != nil {
			return err
		}
	}
	// A row in meta means the lookup was done; found = 0 means it matched nothing.
	_, err = s.db.Exec(`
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
		CREATE TABLE IF NOT EXISTS seasons (
			tmdb_id INTEGER NOT NULL,
			season  INTEGER NOT NULL,
			data    TEXT NOT NULL,
			PRIMARY KEY (tmdb_id, season)
		)`)
	return err
}

func (s *Store) Close() error { return s.db.Close() }

// ---- torrents ----

// SaveTorrent remembers a torrent across restarts. Exactly one of magnet and
// metainfo is expected to be set.
func (s *Store) SaveTorrent(id, magnet string, metainfo []byte) error {
	_, err := s.db.Exec(`INSERT INTO torrents (id, magnet, metainfo, added_at) VALUES (?, ?, ?, ?)
		ON CONFLICT(id) DO NOTHING`, id, magnet, metainfo, time.Now().Unix())
	return err
}

// SetOrigin records where a torrent came from and what the catalogue should
// be asked about it.
func (s *Store) SetOrigin(id, origin, query string) error {
	return s.updateTorrent(`UPDATE torrents SET origin = ?, query = ? WHERE id = ?`, origin, query, id)
}

// DeleteTorrent forgets a torrent and everything recorded about its files.
func (s *Store) DeleteTorrent(id string) error {
	for _, q := range []string{
		`DELETE FROM meta WHERE torrent_id = ?`,
		`DELETE FROM probes WHERE torrent_id = ?`,
		`DELETE FROM watch WHERE key LIKE ? || '/%'`,
		`DELETE FROM torrents WHERE id = ?`,
	} {
		if _, err := s.db.Exec(q, id); err != nil {
			return err
		}
	}
	return nil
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

// Records returns the viewer's decisions about every torrent, keyed by id.
func (s *Store) Records() (map[string]TorrentRecord, error) {
	rows, err := s.db.Query(`SELECT id, added_at, title, match_id, match_type, origin, query FROM torrents`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]TorrentRecord{}
	for rows.Next() {
		var id string
		var r TorrentRecord
		if err := rows.Scan(&id, &r.AddedAt, &r.Title, &r.MatchID, &r.MatchType, &r.Origin, &r.Query); err != nil {
			return nil, err
		}
		out[id] = r
	}
	return out, rows.Err()
}

// SetTitle gives a torrent a custom name; "" removes it. The cached lookup is
// forgotten, because the name is also what the catalogue is asked about.
func (s *Store) SetTitle(id, title string) error {
	if err := s.updateTorrent(`UPDATE torrents SET title = ? WHERE id = ?`, title, id); err != nil {
		return err
	}
	_, err := s.db.Exec(`DELETE FROM meta WHERE torrent_id = ?`, id)
	return err
}

// SetMatch pins a torrent to a TMDB entry and forgets the cached lookup, so
// the catalogue fetches the pinned one. A zero id returns it to matching by name.
func (s *Store) SetMatch(id string, tmdbID int, mediaType string) error {
	if err := s.updateTorrent(`UPDATE torrents SET match_id = ?, match_type = ? WHERE id = ?`, tmdbID, mediaType, id); err != nil {
		return err
	}
	_, err := s.db.Exec(`DELETE FROM meta WHERE torrent_id = ?`, id)
	return err
}

func (s *Store) updateTorrent(query string, args ...any) error {
	res, err := s.db.Exec(query, args...)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNotFound
	}
	return nil
}

// ---- watch history and lists ----

// SaveWatch records where playback of a file stopped.
func (s *Store) SaveWatch(key string, e WatchEntry) error {
	_, err := s.db.Exec(`INSERT OR REPLACE INTO watch (key, position_ms, duration_ms, watched_at, finished) VALUES (?, ?, ?, ?, ?)`,
		key, e.PositionMs, e.DurationMs, e.WatchedAt, e.Finished)
	return err
}

// SetFinished marks files as watched or not, without having played them.
func (s *Store) SetFinished(keys []string, finished bool) error {
	now := time.Now().UnixMilli()
	for _, key := range keys {
		var err error
		if finished {
			_, err = s.db.Exec(`INSERT INTO watch (key, position_ms, duration_ms, watched_at, finished) VALUES (?, 0, 0, ?, 1)
				ON CONFLICT(key) DO UPDATE SET position_ms = 0, finished = 1, watched_at = excluded.watched_at`, key, now)
		} else {
			_, err = s.db.Exec(`DELETE FROM watch WHERE key = ?`, key)
		}
		if err != nil {
			return err
		}
	}
	return nil
}

func (s *Store) Watch() (map[string]WatchEntry, error) {
	rows, err := s.db.Query(`SELECT key, position_ms, duration_ms, watched_at, finished FROM watch`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]WatchEntry{}
	for rows.Next() {
		var key string
		var e WatchEntry
		if err := rows.Scan(&key, &e.PositionMs, &e.DurationMs, &e.WatchedAt, &e.Finished); err != nil {
			return nil, err
		}
		out[key] = e
	}
	return out, rows.Err()
}

// SetListed puts a title on a list ("favorite", "later") or takes it off.
func (s *Store) SetListed(titleID, list string, on bool) error {
	var err error
	if on {
		_, err = s.db.Exec(`INSERT OR IGNORE INTO lists (title_id, list, added_at) VALUES (?, ?, ?)`, titleID, list, time.Now().Unix())
	} else {
		_, err = s.db.Exec(`DELETE FROM lists WHERE title_id = ? AND list = ?`, titleID, list)
	}
	return err
}

// Listed returns the title ids on a list, most recently added first.
func (s *Store) Listed(list string) ([]string, error) {
	rows, err := s.db.Query(`SELECT title_id FROM lists WHERE list = ? ORDER BY added_at DESC`, list)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []string{}
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		out = append(out, id)
	}
	return out, rows.Err()
}

// ---- settings ----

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

// ---- caches ----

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
