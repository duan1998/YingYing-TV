package main

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"regexp"
	"unicode/utf8"
)

const (
	faultLifetime = 7 * 86400
	faultHistory  = 12
	// Remember retries even after a newer batch has displaced a visible row.
	receiptHistory = 64
)

var noncePattern = regexp.MustCompile("^[a-f0-9]{32}$")

// Only these fields are persisted in the data visible to the owner.
type faultBatch struct {
	ID      int64          `json:"id"`
	At      int64          `json:"at"`
	SDK     int            `json:"sdk"`
	Version int            `json:"version"`
	Counts  map[string]int `json:"counts"`
}

type faultReceipt struct {
	At     int64
	Digest string
}

type pollInput struct {
	Version int
	Auto    *bool
	Nonce   string
	Fault   faultBatch
}

// Decode only the exact keys declared by this protocol. Go's standard struct
// decoding accepts case variants, repeated keys and null scalar values.
func exactObject(body []byte, fields map[string]any) bool {
	if !utf8.Valid(body) {
		return false
	}
	d := json.NewDecoder(bytes.NewReader(body))
	if t, err := d.Token(); err != nil || t != json.Delim('{') {
		return false
	}
	for d.More() {
		t, err := d.Token()
		key, ok := t.(string)
		dst, allowed := fields[key]
		if err != nil || !ok || !allowed {
			return false
		}
		delete(fields, key)
		var raw json.RawMessage
		if d.Decode(&raw) != nil || bytes.Equal(raw, []byte("null")) || json.Unmarshal(raw, dst) != nil {
			return false
		}
	}
	t, err := d.Token()
	return err == nil && t == json.Delim('}') && d.Decode(&struct{}{}) == io.EOF
}

func (p *pollInput) decode(body []byte) bool {
	var fault, counts json.RawMessage
	if !exactObject(body, obj{"version": &p.Version, "auto": &p.Auto, "fault": &fault}) ||
		p.Version < 1 || p.Version > 1000000 {
		return false
	}
	if fault == nil {
		return true
	}
	f := &p.Fault
	// Consent must accompany this payload even when a previous poll opted in.
	if p.Auto == nil || !*p.Auto || !exactObject(fault, obj{
		"nonce": &p.Nonce, "sdk": &f.SDK, "version": &f.Version, "counts": &counts,
	}) || !noncePattern.MatchString(p.Nonce) || f.SDK < 19 || f.SDK > 200 ||
		f.Version < 1 || f.Version > 1000000 {
		return false
	}
	names := [...]string{"FETCH_FAIL", "SEG_FAIL", "PLAYER_ERROR", "STALL", "CRASH", "ART_ERROR"}
	values := [len(names)]int{}
	fields := obj{}
	for i, name := range names {
		fields[name] = &values[i]
	}
	if !exactObject(counts, fields) {
		return false
	}
	f.Counts = make(map[string]int)
	for i, name := range names {
		if _, absent := fields[name]; absent {
			continue
		}
		if values[i] < 1 || values[i] > 9999 {
			return false
		}
		f.Counts[name] = values[i]
	}
	return len(f.Counts) != 0
}

func (db *state) expireFaults(d *device, now int64) bool {
	old := len(d.Faults)
	for len(d.Faults) > 0 && now-d.Faults[0].At >= faultLifetime {
		d.Faults = d.Faults[1:]
	}
	receipts := db.FaultReceipts[d.ID]
	before := len(receipts)
	for len(receipts) > 0 && now-receipts[0].At >= faultLifetime {
		receipts = receipts[1:]
	}
	if before != len(receipts) {
		if len(receipts) == 0 {
			delete(db.FaultReceipts, d.ID)
		} else {
			db.FaultReceipts[d.ID] = receipts
		}
	}
	return old != len(d.Faults) || before != len(receipts)
}

// Caller holds s.mu and commits atomically before writing any acknowledgement.
func (s *server) poll(d *device, body []byte, now int64) (obj, bool, int) {
	var p pollInput
	if !p.decode(body) {
		return nil, false, http.StatusBadRequest
	}
	dirty := d.Version != p.Version || now-d.Seen >= 60
	if p.Nonce != "" {
		digest := hash(p.Nonce)
		receipts := s.db.FaultReceipts[d.ID]
		replay, recent := false, 0
		for _, r := range receipts {
			if r.Digest == digest {
				replay = true
			}
			if now-r.At < 60 {
				recent++
			}
		}
		if !replay {
			// Rolling limit survives a restart and does not consume replay slots.
			if recent >= 4 {
				return nil, false, http.StatusTooManyRequests
			}
			p.Fault.ID, p.Fault.At = s.next(), now
			d.Faults = append(d.Faults, p.Fault)
			if len(d.Faults) > faultHistory {
				d.Faults = d.Faults[len(d.Faults)-faultHistory:]
			}
			if s.db.FaultReceipts == nil {
				s.db.FaultReceipts = make(map[int64][]faultReceipt)
			}
			receipts = append(receipts, faultReceipt{At: now, Digest: digest})
			if len(receipts) > receiptHistory {
				receipts = receipts[len(receipts)-receiptHistory:]
			}
			s.db.FaultReceipts[d.ID] = receipts
			dirty = true
		}
	}
	if p.Auto != nil {
		if d.Auto == nil || *d.Auto != *p.Auto {
			d.Auto = p.Auto
			dirty = true
		}
		if !*p.Auto && (len(d.Faults) > 0 || len(s.db.FaultReceipts[d.ID]) > 0) {
			d.Faults = []faultBatch{}
			delete(s.db.FaultReceipts, d.ID)
			dirty = true
		}
	}
	if dirty {
		d.Seen = now
		d.Version = p.Version
	}
	out := obj{"member": d.Member, "request": d.Request, "notice": s.db.Notice, "release": s.release(), "supportsFaults": true}
	if p.Nonce != "" {
		out["accepted"] = p.Nonce
	}
	return out, dirty, http.StatusOK
}
