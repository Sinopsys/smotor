// Copyright (c) 2026 sinopsys. Original project: smotor, https://github.com/Sinopsys/smotor
// Licensed under the GNU AGPL v3; see LICENSE, NOTICE and TRADEMARK.md.

package main

import (
	"path"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

// A Title is what the viewer browses: one film or one series, however many
// torrents carry it.
type Title struct {
	ID      string `json:"id"`
	Kind    string `json:"kind"` // "movie" or "series"
	Name    string `json:"name"` // shown when there is no catalogue match
	Ready   bool   `json:"ready"`
	AddedAt int64  `json:"addedAt"` // Unix seconds of the newest torrent carrying it
	// TorrentIDs are the torrents that carry the title, for managing it.
	TorrentIDs []string `json:"torrentIds"`
	Meta       *Meta    `json:"meta,omitempty"`
	Sources    []Source `json:"sources,omitempty"` // films: the playable versions
	Seasons    []Season `json:"seasons,omitempty"` // series
}

type Season struct {
	Number   int       `json:"number"`
	Episodes []Episode `json:"episodes"`
}

type Episode struct {
	Number   int      `json:"number"`
	Name     string   `json:"name,omitempty"`
	Overview string   `json:"overview,omitempty"`
	Still    string   `json:"still,omitempty"` // URL path on this server
	Runtime  int      `json:"runtime,omitempty"`
	Sources  []Source `json:"sources"`
}

// A Source is one playable file: one version of a film or an episode.
type Source struct {
	TorrentID string    `json:"torrentId"`
	File      int       `json:"file"`
	Quality   string    `json:"quality,omitempty"` // "1080p", "720p · REDUX"; empty when unknown
	Size      int64     `json:"size"`
	Subtitles []Sidecar `json:"subtitles,omitempty"`
}

// A Sidecar is a subtitle file that sits next to the video in the torrent.
type Sidecar struct {
	File int    `json:"file"`
	Ext  string `json:"ext"`
	Tag  string `json:"tag,omitempty"` // what the file name adds to the video's: usually a language code
}

// EpisodeMeta is the catalogue's description of an episode.
type EpisodeMeta struct {
	Number   int    `json:"number"`
	Name     string `json:"name,omitempty"`
	Overview string `json:"overview,omitempty"`
	Still    string `json:"still,omitempty"`
	Runtime  int    `json:"runtime,omitempty"`
}

// titleSources are the lookups BuildTitles needs; they only read caches.
type titleSources struct {
	meta    map[string]*Meta
	records map[string]TorrentRecord
	season  func(tmdbID, season int) []EpisodeMeta
	quality func(torrentID string, file int) string // from a stored probe, "" if none
}

// BuildTitles groups torrents into films and series. Torrents matched to the
// same catalogue entry become versions of one title.
func BuildTitles(torrents []TorrentInfo, src titleSources) []Title {
	byID := map[string]*Title{}
	var order []string
	// season -> episode -> sources, per title
	episodes := map[string]map[int]map[int][]Source{}

	for _, t := range torrents {
		meta := src.meta[t.ID]
		record := src.records[t.ID]
		groups := videoGroups(t)
		series := len(groups) > 1 || (meta != nil && meta.MediaType == "tv")

		id := "torrent-" + t.ID
		if meta != nil && meta.TMDBID != 0 {
			id = meta.MediaType + "-" + strconv.Itoa(meta.TMDBID)
		}
		title := byID[id]
		if title == nil {
			title = &Title{ID: id, Kind: "movie", Name: t.Name, Meta: meta}
			byID[id] = title
			order = append(order, id)
		}
		if record.Title != "" {
			// The viewer's own name wins over both the torrent's and the catalogue's.
			title.Name = record.Title
			if title.Meta != nil {
				renamed := *title.Meta
				renamed.Title = record.Title
				title.Meta = &renamed
			}
		}
		title.Ready = title.Ready || t.Ready
		title.AddedAt = max(title.AddedAt, record.AddedAt)
		title.TorrentIDs = append(title.TorrentIDs, t.ID)
		if series {
			title.Kind = "series"
		}

		onlyVideo := len(groups) == 1 && len(groups[0].files) == 1
		for position, group := range groups {
			var sources []Source
			for _, f := range group.files {
				sources = append(sources, Source{
					TorrentID: t.ID, File: f.Index, Size: f.Size,
					Quality:   versionLabel(src.quality(t.ID, f.Index), f, t.Name, len(group.files) > 1),
					Subtitles: sidecars(t, f, onlyVideo),
				})
			}
			if !series {
				title.Sources = append(title.Sources, sources...)
				continue
			}
			season, episode := episodeNumber(group.name, position)
			if episodes[id] == nil {
				episodes[id] = map[int]map[int][]Source{}
			}
			if episodes[id][season] == nil {
				episodes[id][season] = map[int][]Source{}
			}
			episodes[id][season][episode] = append(episodes[id][season][episode], sources...)
		}
	}

	titles := make([]Title, 0, len(order))
	for _, id := range order {
		title := byID[id]
		for seasonNumber, eps := range episodes[id] {
			season := Season{Number: seasonNumber}
			var described []EpisodeMeta
			if title.Meta != nil && title.Meta.MediaType == "tv" {
				described = src.season(title.Meta.TMDBID, seasonNumber)
			}
			for number, sources := range eps {
				episode := Episode{Number: number, Sources: sources}
				for _, d := range described {
					if d.Number == number {
						episode.Name, episode.Overview, episode.Still, episode.Runtime = d.Name, d.Overview, d.Still, d.Runtime
					}
				}
				season.Episodes = append(season.Episodes, episode)
			}
			sort.Slice(season.Episodes, func(i, j int) bool { return season.Episodes[i].Number < season.Episodes[j].Number })
			title.Seasons = append(title.Seasons, season)
		}
		sort.Slice(title.Seasons, func(i, j int) bool { return title.Seasons[i].Number < title.Seasons[j].Number })
		titles = append(titles, *title)
	}
	sort.SliceStable(titles, func(i, j int) bool { return displayName(titles[i]) < displayName(titles[j]) })
	return titles
}

func displayName(t Title) string {
	if t.Meta != nil {
		return strings.ToLower(t.Meta.Title)
	}
	return strings.ToLower(t.Name)
}

// A videoGroup is one film or episode inside a torrent. It usually has a
// single file; archives that ship the same video in several encodings
// ("Film.mp4", "Film_512kb.mp4", "Film.avi") have one group with several.
type videoGroup struct {
	name  string // file name of the first version, for reading episode numbers
	files []FileInfo
}

var encodingSuffix = regexp.MustCompile(`(?i)(_512kb|_h264|\.ia)$`)

// videoGroups returns the torrent's videos in reading order ("2" before "10"),
// with different encodings of the same video folded together.
func videoGroups(t TorrentInfo) []videoGroup {
	var videos []FileInfo
	for _, f := range t.Files {
		if f.Video {
			videos = append(videos, f)
		}
	}
	sort.SliceStable(videos, func(i, j int) bool { return naturalLess(videos[i].Path, videos[j].Path) })

	var groups []videoGroup
	index := map[string]int{}
	for _, f := range videos {
		base := strings.TrimSuffix(f.Path, path.Ext(f.Path))
		key := strings.ToLower(encodingSuffix.ReplaceAllString(base, ""))
		if i, ok := index[key]; ok {
			groups[i].files = append(groups[i].files, f)
			continue
		}
		index[key] = len(groups)
		groups = append(groups, videoGroup{name: path.Base(f.Path), files: []FileInfo{f}})
	}
	for i := range groups {
		groups[i].files = playable(groups[i].files)
	}
	return groups
}

// playable drops encodings a TV cannot decode when the group has another one.
func playable(files []FileInfo) []FileInfo {
	var kept []FileInfo
	for _, f := range files {
		if ext := strings.ToLower(path.Ext(f.Path)); ext != ".ogv" {
			kept = append(kept, f)
		}
	}
	if len(kept) == 0 {
		return files
	}
	return kept
}

var (
	seasonEpisode = regexp.MustCompile(`(?i)s(\d{1,2})[ ._-]?e(\d{1,3})`)
	crossEpisode  = regexp.MustCompile(`(?i)\b(\d{1,2})x(\d{2,3})\b`)
	plainEpisode  = regexp.MustCompile(`(?i)(?:episode|ep|серия|выпуск)[ ._-]*(\d{1,3})`)
)

// episodeNumber reads "S01E05", "1x05" or "Episode 5" out of a file name. A
// name with none of these is numbered by its position in the torrent.
func episodeNumber(name string, position int) (season, episode int) {
	if m := seasonEpisode.FindStringSubmatch(name); m != nil {
		season, _ = strconv.Atoi(m[1])
		episode, _ = strconv.Atoi(m[2])
		return season, episode
	}
	if m := crossEpisode.FindStringSubmatch(name); m != nil {
		season, _ = strconv.Atoi(m[1])
		episode, _ = strconv.Atoi(m[2])
		return season, episode
	}
	if m := plainEpisode.FindStringSubmatch(name); m != nil {
		episode, _ = strconv.Atoi(m[1])
		return 1, episode
	}
	return 1, position + 1
}

var (
	resolution4K   = regexp.MustCompile(`(?i)\b(2160p|4k|uhd)\b`)
	resolution1080 = regexp.MustCompile(`(?i)\b1080[pi]\b`)
	resolution720  = regexp.MustCompile(`(?i)\b720p\b`)
	resolutionSD   = regexp.MustCompile(`(?i)\b(480p|576p|dvdrip|satrip)\b`)
	editionTag     = regexp.MustCompile(`(?i)\b(redux|extended|remux|uncut|unrated|imax)\b`)
)

// qualityLabel names a version the way a viewer would choose between them. A
// probed resolution wins over what the names claim.
func qualityLabel(probed string, fileName, torrentName string) string {
	label := probed
	for _, name := range []string{fileName, torrentName} {
		if label != "" {
			break
		}
		switch {
		case resolution4K.MatchString(name):
			label = "4K"
		case resolution1080.MatchString(name):
			label = "1080p"
		case resolution720.MatchString(name):
			label = "720p"
		case resolutionSD.MatchString(name):
			label = "SD"
		}
	}
	if edition := editionTag.FindString(fileName); edition != "" {
		edition = strings.ToUpper(edition)
		if label == "" {
			return edition
		}
		return label + " · " + edition
	}
	return label
}

// versionLabel names one file among the versions of a video. Encodings of the
// same video differ by container and bitrate rather than by resolution, so
// those are added when there is more than one.
func versionLabel(probed string, f FileInfo, torrentName string, hasSiblings bool) string {
	fileName := path.Base(f.Path)
	label := qualityLabel(probed, fileName, torrentName)
	if !hasSiblings {
		return label
	}
	parts := []string{}
	if label != "" {
		parts = append(parts, label)
	}
	parts = append(parts, strings.ToUpper(strings.TrimPrefix(path.Ext(fileName), ".")))
	if strings.Contains(strings.ToLower(fileName), "_512kb") {
		parts = append(parts, "512 кбит/с")
	}
	return strings.Join(parts, " · ")
}

func resolutionName(width, height int) string {
	switch {
	case width >= 3800 || height >= 2000:
		return "4K"
	case width >= 1900 || height >= 1000:
		return "1080p"
	case width >= 1260 || height >= 700:
		return "720p"
	case width > 0:
		return "SD"
	}
	return ""
}

var subtitleExt = map[string]bool{".srt": true, ".vtt": true, ".ass": true, ".ssa": true}

// sidecars finds the subtitle files that belong to a video: named after it
// ("Film.ru.srt" next to "Film.mkv"), or all of them when it is the only video.
func sidecars(t TorrentInfo, video FileInfo, onlyVideo bool) []Sidecar {
	videoBase := strings.TrimSuffix(path.Base(video.Path), path.Ext(video.Path))
	var named, all []Sidecar
	for _, f := range t.Files {
		ext := strings.ToLower(path.Ext(f.Path))
		if !subtitleExt[ext] {
			continue
		}
		base := strings.TrimSuffix(path.Base(f.Path), path.Ext(f.Path))
		tag := base
		belongs := strings.HasPrefix(strings.ToLower(base), strings.ToLower(videoBase))
		if belongs {
			tag = strings.Trim(base[len(videoBase):], "._- ")
		}
		s := Sidecar{File: f.Index, Ext: strings.TrimPrefix(ext, "."), Tag: tag}
		all = append(all, s)
		if belongs {
			named = append(named, s)
		}
	}
	if len(named) == 0 && onlyVideo {
		return all
	}
	return named
}

// naturalLess orders names the way people read them: digits compare as numbers.
func naturalLess(a, b string) bool {
	a, b = strings.ToLower(a), strings.ToLower(b)
	for a != "" && b != "" {
		if isDigit(a[0]) && isDigit(b[0]) {
			na, restA := leadingNumber(a)
			nb, restB := leadingNumber(b)
			if na != nb {
				return na < nb
			}
			a, b = restA, restB
			continue
		}
		if a[0] != b[0] {
			return a[0] < b[0]
		}
		a, b = a[1:], b[1:]
	}
	return len(a) < len(b)
}

func isDigit(c byte) bool { return c >= '0' && c <= '9' }

func leadingNumber(s string) (n int, rest string) {
	i := 0
	for i < len(s) && isDigit(s[i]) {
		if n < 1<<40 {
			n = n*10 + int(s[i]-'0')
		}
		i++
	}
	return n, s[i:]
}
