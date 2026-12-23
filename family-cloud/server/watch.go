package main

import (
	"math"
	"net/http"
	"strconv"
)

const (
	inviteTTL    = 600
	kinLimit     = 6
	watchHistory = 120
)

type watchItem struct {
	Show     string `json:"show"`
	Episode  string `json:"episode"`
	Position int64  `json:"position"`
	Duration int64  `json:"duration"`
	Rev      int64  `json:"rev"`
}

func (item watchItem) valid() bool {
	return validHash.MatchString(item.Show) && validHash.MatchString(item.Episode) &&
		item.Position > 0 && item.Position <= item.Duration && item.Duration <= 7*86400
}

func (db *state) profileSize(profile int64) int {
	count := 0
	for _, d := range db.Devices {
		if d.Profile == profile {
			count++
		}
	}
	return count
}

func (s *server) closeProfileInvites(profile int64) {
	for code, i := range s.invites {
		if i.profile == profile {
			delete(s.invites, code)
		}
	}
}

// The first device ID remains the profile ID even when that device is
// revoked. IDs come from the persisted, monotonically increasing sequence.
func (db *state) validWatch() bool {
	count := make(map[int64]int)
	for _, d := range db.Devices {
		if d.Profile == 0 {
			continue
		}
		count[d.Profile]++
		if d.Profile < 0 || d.Profile > d.ID || d.ID > db.Seq || count[d.Profile] > kinLimit {
			return false
		}
	}
	for profile, items := range db.Watch {
		if count[profile] == 0 || len(items) > watchHistory {
			return false
		}
		seen := make(map[string]bool)
		for i, item := range items {
			if !item.valid() || seen[item.Show] || item.Rev < 1 || (i > 0 && item.Rev >= items[i-1].Rev) {
				return false
			}
			seen[item.Show] = true
		}
	}
	return true
}

// The caller authenticates d, holds s.mu and saves successful mutations
// atomically. Status 0 delegates to the original strict heartbeat decoder.
func (s *server) watchPoll(d *device, body []byte, now int64) (obj, bool, int) {
	var op string
	var next watchItem
	var base int64
	fields := obj{"watch": &op, "show": &next.Show, "episode": &next.Episode,
		"position": &next.Position, "duration": &next.Duration, "base": &base}
	if !exactObject(body, fields) || op == "" {
		return nil, false, 0
	}
	if d.Profile == 0 {
		return nil, false, http.StatusForbidden
	}
	history := s.db.Watch[d.Profile]
	if history == nil {
		history = []watchItem{}
	}
	id := strconv.FormatInt(d.ID, 10)
	if op == "read" && len(fields) == 5 {
		if !s.allow("watch-read:"+id, 30) {
			return nil, false, http.StatusTooManyRequests
		}
		return obj{"profile": d.Profile, "items": history}, false, http.StatusOK
	}
	if op != "put" || len(fields) != 0 || !next.valid() || base < 0 {
		return nil, false, http.StatusBadRequest
	}
	if !s.allow("watch-put:"+id, 30) {
		return nil, false, http.StatusTooManyRequests
	}
	var current *watchItem
	index := len(history)
	for i, item := range history {
		if item.Show == next.Show {
			current = &history[i]
			index = i
			break
		}
	}
	if (current == nil && base != 0) || (current != nil && base != current.Rev) {
		return obj{"profile": d.Profile, "accepted": false, "item": current}, false, http.StatusOK
	}
	// A per-profile revision avoids reliance on client/server clocks. The
	// newest revision always survives eviction, even for a repeat episode.
	next.Rev = 1
	if len(history) != 0 {
		if history[0].Rev == math.MaxInt64 {
			return nil, false, http.StatusConflict
		}
		next.Rev = history[0].Rev + 1
	}
	if index == len(history) && len(history) < watchHistory {
		history = append(history, watchItem{})
	}
	index = min(index, len(history)-1)
	copy(history[1:index+1], history[:index])
	history[0] = next
	if s.db.Watch == nil {
		s.db.Watch = make(map[int64][]watchItem)
	}
	s.db.Watch[d.Profile] = history
	d.Seen = now
	return obj{"profile": d.Profile, "accepted": true, "item": next}, true, http.StatusOK
}
