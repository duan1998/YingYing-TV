package main

import (
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

// In-process handler regression. No real sessions, network listeners or media.
func TestPairedHouseholdConcurrentPoll(t *testing.T) {
	const devices = 24
	const readers = 4
	const owner = "offline-test-owner"
	root := t.TempDir()
	stateFile := filepath.Join(root, "household.json")
	now := int64(1800000000)
	open := func() *server {
		s, err := load(stateFile, root, hash(owner))
		if err != nil {
			t.Fatal(err)
		}
		s.now = func() int64 { return now }
		return s
	}
	s := open()
	call := func(path, token, body string) *httptest.ResponseRecorder {
		method := "POST"
		if body == "" {
			method = "GET"
		}
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Content-Type", "application/json")
		if token != "" {
			r.Header.Set("Authorization", "Bearer "+token)
		}
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		return w
	}
	var keys [devices]string
	seen := map[string]bool{}
	member := func(i int) string { return fmt.Sprintf("member-%02d", i+1) }
	for i := range keys {
		// Stay within the normal limit of eight pair attempts per IP per minute.
		if i > 0 && i%8 == 0 {
			now += 60
		}
		w := call("/admin/invite", owner, fmt.Sprintf(`{"member":%q}`, member(i)))
		var inv struct{ Code string }
		if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &inv) != nil || !digits.MatchString(inv.Code) {
			t.Fatalf("invite %d failed (%d)", i, w.Code)
		}
		w = call("/v1/pair", "", fmt.Sprintf(`{"code":%q,"version":31}`, inv.Code))
		var paired struct{ Token, Member string }
		if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &paired) != nil || paired.Token == "" ||
			seen[paired.Token] || paired.Member != member(i) {
			t.Fatalf("pair %d failed (%d)", i, w.Code)
		}
		keys[i] = paired.Token
		seen[paired.Token] = true
	}
	nonce := func(i, round int) string { return fmt.Sprintf("%032x", round*1000+i+1) }
	count := func(i, round int) int { return (round-1)*100 + i + 1 }

	checkState := func(w *httptest.ResponseRecorder, minBatches, maxBatches int) {
		t.Helper()
		var view struct {
			SupportsFaults bool
			Devices        []device
		}
		if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &view) != nil || !view.SupportsFaults || len(view.Devices) != devices {
			t.Fatalf("admin snapshot failed (%d), device count=%d", w.Code, len(view.Devices))
		}
		raw := w.Body.String()
		ids := map[int64]bool{}
		for _, d := range view.Devices {
			i := int(d.ID) - 1
			if i < 0 || i >= devices || ids[d.ID] || d.Member != member(i) {
				t.Fatal("wrong device mapping")
			}
			ids[d.ID] = true
			if strings.Contains(raw, keys[i]) || strings.Contains(raw, hash(keys[i])) ||
				strings.Contains(raw, nonce(i, 1)) || strings.Contains(raw, nonce(i, 2)) {
				t.Fatal("private data in admin view")
			}
			if len(d.Faults) < minBatches || len(d.Faults) > maxBatches ||
				(len(d.Faults) > 0 && (d.Auto == nil || !*d.Auto || d.Version != 32)) {
				t.Fatalf("invalid state for device %d", d.ID)
			}
			for j, b := range d.Faults {
				if b.ID <= devices || ids[b.ID] || b.Version != 32 || b.SDK != 21+i ||
					len(b.Counts) != 2 || b.Counts["STALL"] != count(i, j+1) || b.Counts["PLAYER_ERROR"] != i+1 {
					t.Fatalf("misattributed or duplicated batch, device %d round %d", d.ID, j+1)
				}
				ids[b.ID] = true
			}
		}
	}
	checkState(call("/admin/state", owner, ""), 0, 0)
	for wave, round := range []int{1, 2, 2} {
		if wave == 2 {
			s = open()
		} // replay the second batch after restart
		now += 75
		var ready, done sync.WaitGroup
		var results [devices + readers]*httptest.ResponseRecorder
		gate := make(chan struct{})
		ready.Add(len(results))
		done.Add(len(results))
		for i := range results {
			go func() {
				defer done.Done()
				ready.Done()
				<-gate
				if i >= devices {
					results[i] = call("/admin/state", owner, "")
					return
				}
				body := fmt.Sprintf(`{"version":32,"auto":true,"fault":{"nonce":%q,"sdk":%d,"version":32,"counts":{"STALL":%d,"PLAYER_ERROR":%d}}}`, nonce(i, round), 21+i, count(i, round), i+1)
				results[i] = call("/v1/poll", keys[i], body)
			}()
		}
		ready.Wait()
		close(gate)
		done.Wait()
		for i, w := range results {
			if i >= devices {
				checkState(w, wave, round)
				continue
			}
			var out struct {
				SupportsFaults   bool
				Accepted, Member string
			}
			if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &out) != nil || !out.SupportsFaults ||
				out.Accepted != nonce(i, round) || out.Member != member(i) || strings.Contains(w.Body.String(), "counts") {
				t.Fatalf("poll response mismatch at wave %d for device %d (%d)", wave+1, i+1, w.Code)
			}
		}
		checkState(call("/admin/state", owner, ""), round, round)
		t.Logf("wave %d: %d simultaneous polls, %d concurrent state reads, %d independent stored batches", wave+1, devices, readers, round*devices)
	}
}
