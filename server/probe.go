package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os/exec"
	"strconv"
	"strings"
)

// MediaInfo describes the tracks inside one video file.
type MediaInfo struct {
	Duration  float64         `json:"duration"` // seconds
	Video     *VideoTrack     `json:"video,omitempty"`
	Audio     []AudioTrack    `json:"audio"`
	Subtitles []SubtitleTrack `json:"subtitles"`
}

type VideoTrack struct {
	Codec  string `json:"codec"`
	Width  int    `json:"width"`
	Height int    `json:"height"`
	HDR    bool   `json:"hdr"`
}

// AudioTrack.Index counts audio tracks only, in file order: 0 is the first audio track.
type AudioTrack struct {
	Index    int    `json:"index"`
	Language string `json:"language,omitempty"`
	Title    string `json:"title,omitempty"`
	Codec    string `json:"codec"`
	Channels int    `json:"channels"`
	Default  bool   `json:"default"`
}

type SubtitleTrack struct {
	Index    int    `json:"index"`
	Language string `json:"language,omitempty"`
	Title    string `json:"title,omitempty"`
	Codec    string `json:"codec"`
}

// Probe reads the container headers of a stream with ffprobe. For a torrent
// that has not been touched yet this waits for the first and last pieces.
func Probe(ctx context.Context, streamURL string) (*MediaInfo, error) {
	cmd := exec.CommandContext(ctx, ffprobePath(),
		"-v", "error", "-print_format", "json", "-show_format", "-show_streams", streamURL)
	hideWindow(cmd)
	out, err := cmd.Output()
	if err != nil {
		if exit, ok := err.(*exec.ExitError); ok {
			return nil, fmt.Errorf("ffprobe: %s", strings.TrimSpace(string(exit.Stderr)))
		}
		return nil, fmt.Errorf("ffprobe: %w", err)
	}
	var raw struct {
		Format struct {
			Duration string `json:"duration"`
		} `json:"format"`
		Streams []struct {
			CodecType     string            `json:"codec_type"`
			CodecName     string            `json:"codec_name"`
			Width         int               `json:"width"`
			Height        int               `json:"height"`
			Channels      int               `json:"channels"`
			ColorTransfer string            `json:"color_transfer"`
			Tags          map[string]string `json:"tags"`
			Disposition   map[string]int    `json:"disposition"`
		} `json:"streams"`
	}
	if err := json.Unmarshal(out, &raw); err != nil {
		return nil, fmt.Errorf("ffprobe output: %w", err)
	}

	info := &MediaInfo{Audio: []AudioTrack{}, Subtitles: []SubtitleTrack{}}
	info.Duration, _ = strconv.ParseFloat(raw.Format.Duration, 64)
	for _, s := range raw.Streams {
		language := s.Tags["language"]
		if language == "und" {
			language = ""
		}
		switch s.CodecType {
		case "video":
			// Cover art is also a "video" stream; the film is the first real one.
			if info.Video == nil && s.Disposition["attached_pic"] == 0 {
				hdr := s.ColorTransfer == "smpte2084" || s.ColorTransfer == "arib-std-b67"
				info.Video = &VideoTrack{Codec: s.CodecName, Width: s.Width, Height: s.Height, HDR: hdr}
			}
		case "audio":
			info.Audio = append(info.Audio, AudioTrack{
				Index: len(info.Audio), Language: language, Title: s.Tags["title"],
				Codec: s.CodecName, Channels: s.Channels, Default: s.Disposition["default"] == 1,
			})
		case "subtitle":
			info.Subtitles = append(info.Subtitles, SubtitleTrack{
				Index: len(info.Subtitles), Language: language, Title: s.Tags["title"], Codec: s.CodecName,
			})
		}
	}
	return info, nil
}
