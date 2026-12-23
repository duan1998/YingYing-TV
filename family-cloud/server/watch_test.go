package main

import (
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const (
	watchRead  = `{"watch":"read"}`
	kinRequest = `{"member":"同名","kin":true}`
)

func issueKin(f *faultTest, body string) string {
	f.Helper()
	v := f.call("/admin/invite", ownerKey, body, 200)
	code := v["code"].(string)
	if !digits.MatchString(code) || v["expires"] != float64(f.unix+600) {
		f.Fatal("invalid invitation")
	}
	return code
}

func pairBody(code string) string {
	return fmt.Sprintf(`{"code":%q,"version":36,"watch":true,"kinOnly":true}`, code)
}
func watchPut(show, episode string, pos, base int) string {
	return fmt.Sprintf(`{"watch":"put","show":%q,"episode":%q,"position":%d,"duration":1000,"base":%d}`,
		hash(show), hash(episode), pos, base)
}

func TestKinPairCompatibilityAndPrivacy(t *testing.T) {
	f := newFaultTest(t)
	kin := issueKin(f, kinRequest)
	for _, fields := range []string{`"version":34`, `"version":36`, `"version":35,"watch":false`} {
		f.call("/v1/pair", "", fmt.Sprintf(`{"code":%q,%s}`, kin, fields), 403)
	}
	// An unmodified 1.0.25 TV can enroll and retrieve its profile after upgrading.
	tv := f.call("/v1/pair", "", fmt.Sprintf(`{"code":%q,"version":35}`, kin), 200)
	pc := f.call("/v1/pair", "", pairBody(kin), 200)
	a, b := tv["token"].(string), pc["token"].(string)
	profile := tv["profile"]
	if a == b || profile.(float64) < 1 || pc["profile"] != profile || tv["member"] != "同名" {
		t.Fatal("expected separate device tokens for one profile")
	}
	row := f.call("/v1/poll", a, `{"version":36}`, 200)
	if row["profile"] != profile || row["supportsWatch"] != true || row["supportsFaults"] != true {
		t.Fatal("heartbeat missing upgrade information")
	}
	if f.call("/v1/poll", tvKey, oldPoll, 200)["profile"] != float64(0) || f.adminDevice(1)["profile"] != float64(0) {
		t.Fatal("an old pairing joined a profile")
	}
	code := issueKin(f, `{"member":"普通"}`)
	f.call("/v1/pair", "", pairBody(code), 403)
	ordinary := strings.Replace(pairBody(code), `,"kinOnly":true`, "", 1)
	member := f.call("/v1/pair", "", ordinary, 200)
	f.call("/v1/pair", "", ordinary, 403)
	if member["profile"] != float64(0) {
		t.Fatal("an ordinary pairing got a profile")
	}
	for _, token := range []string{padKey, member["token"].(string)} {
		f.call("/v1/poll", token, watchRead, 403)
		f.call("/v1/poll", token, watchPut("show", "one", 1, 0), 403)
	}
	f.unix += 600
	f.call("/v1/pair", "", pairBody(kin), 403)
	f.call("/v1/poll", a, watchPut("show", "one", 7, 0), 200)
	f.reopen(f.path)
	history := f.call("/v1/poll", b, watchRead, 200)
	if len(history) != 2 || history["profile"] != profile || len(history["items"].([]any)) != 1 ||
		history["items"].([]any)[0].(obj)["position"] != float64(7) {
		t.Fatal("history lost after expiration or restart")
	}
	view := f.call("/admin/state", ownerKey, "", 200)
	if view["supportsWatch"] != true || f.adminDevice(3)["profile"] != profile || f.adminDevice(4)["profile"] != profile {
		t.Fatal("missing admin profile")
	}
	for _, v := range []obj{view, f.call("/v1/poll", a, oldPoll, 200)} {
		raw, _ := json.Marshal(v)
		for _, secret := range []string{hash("show"), hash("one"), a, b, hash(a), hash(b)} {
			if strings.Contains(string(raw), secret) {
				t.Fatal("private watch data or device credentials leaked")
			}
		}
	}
	// Names are labels, never identity.
	f.unix += 60
	other := f.call("/v1/pair", "", pairBody(issueKin(f, kinRequest)), 200)
	if other["profile"] == profile || len(f.call("/v1/poll", other["token"].(string), watchRead, 200)["items"].([]any)) != 0 {
		t.Fatal("another profile inherited playback")
	}
}

func TestKinRenewRevokeAndRollback(t *testing.T) {
	f := newFaultTest(t)
	path := f.path
	badPath := filepath.Join(filepath.Dir(path), "absent", "state")
	code := issueKin(f, kinRequest)
	f.path = badPath
	f.call("/v1/pair", "", pairBody(code), 500)
	if len(f.db.Devices) != 2 || f.db.Seq != 2 || f.invites[code].profile != 0 || f.invites[code].uses != 0 {
		t.Fatal("enrollment committed in memory before save")
	}
	f.path = path
	a := f.call("/v1/pair", "", pairBody(code), 200)
	token := a["token"].(string)
	f.call("/v1/poll", token, watchPut("show", "one", 3, 0), 200)
	f.reopen(path)
	f.call("/v1/pair", "", pairBody(code), 403) // all invitations are volatile
	f.call("/admin/invite", token, kinRequest, 401)
	for _, body := range []string{`{"member":"x","kin":true,"reuse":2}`, `{"member":"x","kin":true,"reuse":999}`} {
		f.call("/admin/invite", ownerKey, body, 409)
	}
	code = issueKin(f, `{"member":"再配","kin":true,"reuse":3}`)
	b := f.call("/v1/pair", "", pairBody(code), 200)
	if b["profile"] != a["profile"] {
		t.Fatal("renewal forked profile")
	}
	f.call("/admin/revoke", ownerKey, `{"id":3}`, 200)
	f.call("/v1/poll", token, watchRead, 401)
	token = b["token"].(string)
	f.reopen(path)
	if len(f.call("/v1/poll", token, watchRead, 200)["items"].([]any)) != 1 {
		t.Fatal("revoking first member erased sibling history")
	}
	code = issueKin(f, `{"member":"再配","kin":true,"reuse":4}`)
	f.path = badPath
	f.call("/v1/poll", token, watchPut("show", "two", 15, 1), 500)
	f.call("/admin/revoke", ownerKey, `{"id":4}`, 500)
	if _, found := f.invites[code]; !found || f.call("/v1/poll", token, watchRead, 200)["items"].([]any)[0].(obj)["rev"] != float64(1) {
		t.Fatal("failed commit altered invitations or watch history")
	}
	f.path = path
	f.call("/admin/revoke", ownerKey, `{"id":4}`, 200)
	f.call("/v1/pair", "", pairBody(code), 403)
	f.call("/v1/poll", token, watchRead, 401)
	f.reopen(path)
	if len(f.db.Watch) != 0 || len(f.db.Devices) != 2 {
		t.Fatal("orphan profile data after final revoke")
	}
}

func TestKinQuotaAndTime(t *testing.T) {
	f := newFaultTest(t)
	code := issueKin(f, kinRequest)
	results := make(chan *httptest.ResponseRecorder, 7)
	for i := 0; i < cap(results); i++ {
		go func(c string) { results <- recordHTTP(f.server, "/v1/pair", "", pairBody(c)) }(code)
	}
	ok := 0
	for i := 0; i < cap(results); i++ {
		out := <-results
		switch out.Code {
		case 200:
			ok++
		case 403:
		default:
			t.Fatalf("unexpected pair status %d", out.Code)
		}
	}
	if ok != 6 || f.db.profileSize(3) != 6 {
		t.Fatal("concurrent enrollment exceeded limit")
	}
	f.call("/admin/invite", ownerKey, `{"member":"新","kin":true,"reuse":3}`, 409)
	f.call("/admin/revoke", ownerKey, `{"id":4}`, 200)
	f.call("/v1/pair", "", pairBody(code), 403)
	f.unix += 60
	reissue := issueKin(f, `{"member":"新","kin":true,"reuse":3}`)
	f.call("/v1/pair", "", pairBody(reissue), 200)
	f.call("/v1/pair", "", pairBody(reissue), 403)
	code = issueKin(f, kinRequest)
	f.unix-- // refuse to extend a code if the server clock jumps before issuance
	f.call("/v1/pair", "", pairBody(code), 403)
}

func TestWatchStrictPayload(t *testing.T) {
	f := newFaultTest(t)
	for _, body := range []string{
		`{"member":"x","reuse":1}`, `{"member":"x","kin":true,"reuse":0}`,
		`{"member":"x","kin":true,"profile":3}`, `{"member":"x","kin":null}`,
		`{"member":"x","kin":false,"kin":true}`, `{"member":"x","kin":"true"}`,
	} {
		f.call("/admin/invite", ownerKey, body, 400)
	}
	code := issueKin(f, kinRequest)
	for _, extra := range []string{`"watch":true`, `"path":"private"`, `"profile":2`, `"kin":true`} {
		f.call("/v1/pair", "", strings.Replace(pairBody(code), "{", "{"+extra+",", 1), 400)
	}
	a := f.call("/v1/pair", "", pairBody(code), 200)["token"].(string)
	valid := watchPut("show", "episode", 10, 0)
	f.call("/v1/poll", ownerKey, valid, 401)
	f.call("/v1/poll", "", valid, 401)
	for _, body := range []string{`{"watch":"read","show":""}`, `{"watch":"read","profile":1}`,
		`{"watch":"read","version":35}`, `{"watch":"read","op":"catalog"}`, `{"watch":"read","watch":"read"}`,
		`{"Watch":"read"}`, `{"watch":null}`, `{"watch":"put"}`, `{"watch":"delete"}`, valid + "{}"} {
		f.call("/v1/poll", a, body, 400)
	}
	for _, change := range [][2]string{
		{hash("show"), strings.ToUpper(hash("show"))}, {hash("show"), "/private/family"}, {hash("episode"), hash("episode")[:63]},
		{hash("episode"), "https://test.invalid/a"}, {`"position":10`, `"position":0`}, {`"position":10`, `"position":1001`},
		{`"duration":1000`, `"duration":0`}, {`"duration":1000`, `"duration":604801`},
		{`"position":10`, `"position":1.0`}, {`"position":10`, `"position":"10"`},
		{`"base":0`, `"base":null`}, {`"base":0`, `"base":-1`}, {`,"base":0`, ""},
		{`"base":0`, `"base":0,"base":0`}, {`"base":0`, `"base":0,"profile":3`},
		{`"base":0`, `"base":0,"version":35`}, {`"base":0`, `"base":0,"path":"private"`},
		{`"base":0`, `"base":0,"rev":5`}, {`"position":10`, `"position":1e1`},
	} {
		bad := strings.Replace(valid, change[0], change[1], 1)
		if bad == valid {
			t.Fatal("bad fixture")
		}
		f.call("/v1/poll", a, bad, 400)
	}
	if len(f.db.Watch) != 0 {
		t.Fatal("invalid request persisted")
	}
	f.call("/v1/poll", a, strings.Replace(valid, `"duration":1000`, `"duration":604800`, 1), 200)
	disk, err := os.ReadFile(f.path)
	if err != nil || strings.Contains(string(disk), "private") || strings.Contains(string(disk), a) {
		t.Fatal("private data on disk")
	}
}

func TestWatchCASAndRetention(t *testing.T) {
	f := newFaultTest(t)
	code := issueKin(f, kinRequest)
	a := f.call("/v1/pair", "", pairBody(code), 200)["token"].(string)
	b := f.call("/v1/pair", "", pairBody(code), 200)["token"].(string)
	out := f.call("/v1/poll", a, watchPut("show", "one", 10, 1), 200)
	if out["accepted"] != false || out["item"] != nil || len(out) != 3 {
		t.Fatal("missing show CAS conflict")
	}
	out = f.call("/v1/poll", a, watchPut("show", "one", 10, 0), 200)
	if out["accepted"] != true || out["item"].(obj)["rev"] != float64(1) || len(out["item"].(obj)) != 5 {
		t.Fatal("first write")
	}
	results := make(chan *httptest.ResponseRecorder, 2)
	for i, key := range []string{a, b} {
		go func(key, body string) { results <- recordHTTP(f.server, "/v1/poll", key, body) }(key, watchPut("show", "two", 20+i, 1))
	}
	accepted := 0
	var winner float64
	for i := 0; i < 2; i++ {
		r := <-results
		var v obj
		if r.Code != 200 || json.Unmarshal(r.Body.Bytes(), &v) != nil {
			t.Fatal("concurrent put")
		}
		item := v["item"].(obj)
		if v["accepted"] == true {
			accepted++
		}
		if winner == 0 {
			winner = item["position"].(float64)
		}
		if item["position"] != winner || item["rev"] != float64(2) || item["episode"] != hash("two") {
			t.Fatal("CAS conflict failed to report winner")
		}
	}
	if accepted != 1 {
		t.Fatal("two concurrent writes committed")
	}
	f.reopen(f.path)
	f.unix -= 60
	out = f.call("/v1/poll", a, watchPut("show", "one", 1, 2), 200)
	if out["accepted"] != true || out["item"].(obj)["rev"] != float64(3) {
		t.Fatal("CAS should not depend on device time")
	}
	for i := 0; i < 120; i++ {
		if i%30 == 0 {
			f.unix += 60
		}
		v := f.call("/v1/poll", a, watchPut(fmt.Sprint(i), "e", i+1, 0), 200)
		if v["accepted"] != true {
			t.Fatal("new show rejected")
		}
	}
	f.call("/v1/poll", a, watchPut("extra", "e", 1, 0), 429)
	f.call("/v1/poll", b, watchPut("0", "new", 1000, 4), 200)
	f.reopen(f.path)
	rows := f.call("/v1/poll", b, watchRead, 200)["items"].([]any)
	if len(rows) != 120 || rows[0].(obj)["show"] != hash("0") || rows[0].(obj)["rev"] != float64(124) {
		t.Fatal("retention or move-to-front failed")
	}
	for i := 1; i < len(rows); i++ {
		item := rows[i].(obj)
		if item["rev"] != float64(124-i) || item["show"] != hash(fmt.Sprint(120-i)) {
			t.Fatal("incorrect history order")
		}
	}
	out = f.call("/v1/poll", b, watchPut("show", "one", 1, 3), 200)
	if out["accepted"] != false || out["item"] != nil {
		t.Fatal("stale write resurrected an evicted item")
	}
	for i := 1; i < 30; i++ {
		f.call("/v1/poll", b, watchRead, 200)
	}
	f.call("/v1/poll", b, watchRead, 429)
	f.unix += 60
	f.call("/v1/poll", b, watchRead, 200)
}
