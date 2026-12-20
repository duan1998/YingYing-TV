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
	ownerKey = "only-test-owner"
	padKey   = "only-test-pad"
	tvKey    = "only-test-tv"
	oldPoll  = `{"version":31}`
	optOut   = `{"version":32,"auto":false}`
)

type faultTest struct {
	*testing.T
	*server
	unix int64
}

func newFaultTest(t *testing.T) *faultTest {
	t.Helper()
	root := t.TempDir()
	path := filepath.Join(root, "old.json")
	// Actual pre-extension format without auto, faults or private receipts.
	data := fmt.Sprintf(`{"Seq":2,"Devices":{"%s":{"id":1,"member":"Pad","version":31,"seen":1800000000},"%s":{"id":2,"member":"TV","version":31,"seen":1800000000}},"Notice":null,"LastBatch":""}`, hash(padKey), hash(tvKey))
	if err := os.WriteFile(path, []byte(data), 0600); err != nil {
		t.Fatal(err)
	}
	f := &faultTest{T: t, unix: 1800000000}
	f.reopen(path)
	return f
}
func (f *faultTest) reopen(path string) {
	s, err := load(path, filepath.Dir(path), hash(ownerKey))
	if err != nil {
		f.Fatal(err)
	}
	f.server = s
	s.now = func() int64 { return f.unix }
}
func pollBody(n int) string {
	return fmt.Sprintf(`{"version":32,"auto":true,"fault":{"nonce":"%032x","sdk":28,"version":31,"counts":{"PLAYER_ERROR":1,"STALL":2}}}`, n)
}
func recordHTTP(s *server, path, token, body string) *httptest.ResponseRecorder {
	method := "POST"
	if body == "" {
		method = "GET"
	}
	w := httptest.NewRecorder()
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	r.Header.Set("Content-Type", "application/json")
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	s.ServeHTTP(w, r)
	return w
}
func (f *faultTest) call(path, token, body string, want int) obj {
	f.Helper()
	w := recordHTTP(f.server, path, token, body)
	if w.Code != want {
		f.Fatalf("%s got %d want %d", path, w.Code, want)
	}
	var result obj
	if err := json.Unmarshal(w.Body.Bytes(), &result); err != nil {
		f.Fatal(err)
	}
	for _, s := range []string{ownerKey, tvKey, padKey, hash(ownerKey), hash(tvKey), hash(padKey), "FaultReceipts", "Digest", "nonce"} {
		if strings.Contains(w.Body.String(), s) {
			f.Fatal("private value in response")
		}
	}
	if want != 200 && len(result) != 1 {
		f.Fatal("unexpected error details")
	}
	return result
}
func (f *faultTest) adminDevice(id int) obj {
	f.Helper()
	result := f.call("/admin/state", ownerKey, "", 200)
	if result["supportsFaults"] != true {
		f.Fatal("admin feature flag missing")
	}
	for _, item := range result["devices"].([]any) {
		d := item.(obj)
		if d["id"] == float64(id) {
			return d
		}
	}
	f.Fatalf("device %d missing", id)
	return nil
}
func (f *faultTest) send(key string, n int) {
	f.Helper()
	out := f.call("/v1/poll", key, pollBody(n), 200)
	if out["supportsFaults"] != true || out["accepted"] != fmt.Sprintf("%032x", n) {
		f.Fatal("bad ack")
	}
}
func TestOldStatePrivatePollAndManualOptOut(t *testing.T) {
	f := newFaultTest(t)
	old := f.call("/v1/poll", padKey, oldPoll, 200)
	if old["supportsFaults"] != true || old["accepted"] != nil {
		t.Fatal("old poll incompatible")
	}
	pad := f.adminDevice(1)
	if _, ok := pad["auto"]; ok || len(pad["faults"].([]any)) != 0 {
		t.Fatal("invented opt-in for old device")
	}
	f.call("/admin/request", ownerKey, `{"id":1,"action":"diagnose"}`, 200)
	report := `{"requestId":3,"sdk":28,"width":1920,"height":1080,"errors":1,"events":[{"event":"STALL"}]}`
	f.call("/v1/report", padKey, report, 200)
	f.send(padKey, 9)
	f.reopen(f.path)
	f.send(padKey, 9)
	f.call("/v1/poll", padKey, oldPoll, 200)
	pad = f.adminDevice(1)
	if pad["auto"] != true || len(pad["faults"].([]any)) != 1 {
		t.Fatal("replay or legacy poll altered state")
	}
	row := pad["faults"].([]any)[0].(obj)
	if len(row) != 5 || row["at"] != float64(f.unix) || row["id"] != float64(4) || row["version"] != float64(31) ||
		row["sdk"] != float64(28) || row["counts"].(obj)["STALL"] != float64(2) {
		t.Fatal("wrong owner row")
	}
	nonce := fmt.Sprintf("%032x", 9)
	admin, _ := json.Marshal(pad)
	other, _ := json.Marshal(f.call("/v1/poll", tvKey, oldPoll, 200))
	disk, err := os.ReadFile(f.path)
	if err != nil || strings.Contains(string(disk), nonce) || strings.Contains(string(disk), padKey) ||
		strings.Contains(string(admin), nonce) || strings.Contains(string(admin), hash(nonce)) ||
		strings.Contains(string(other), nonce) || strings.Contains(string(other), "PLAYER_ERROR") {
		t.Fatal("secret leakage")
	}
	if len(f.adminDevice(2)["faults"].([]any)) != 0 {
		t.Fatal("cross-device fault")
	}
	f.send(tvKey, 9) // device-local deduplication
	if f.adminDevice(2)["faults"].([]any)[0].(obj)["id"] != float64(5) {
		t.Fatal("IDs are not global")
	}
	out := f.call("/v1/poll", padKey, optOut, 200)
	if out["accepted"] != nil || out["request"].(obj)["action"] != "diagnose" {
		t.Fatal("manual request lost")
	}
	f.reopen(f.path)
	pad = f.adminDevice(1)
	if pad["auto"] != false || len(pad["faults"].([]any)) != 0 || len(f.db.FaultReceipts[1]) != 0 ||
		pad["report"].(obj)["requestId"] != float64(3) || len(f.adminDevice(2)["faults"].([]any)) != 1 {
		t.Fatal("wrong opt-out scope")
	}
	f.call("/v1/ack", padKey, `{"id":3}`, 200)
	f.call("/v1/report", padKey, report, 409)
	f.call("/admin/revoke", ownerKey, `{"id":2}`, 200)
	f.reopen(f.path)
	f.call("/v1/poll", tvKey, pollBody(9), 401)
	if len(f.db.FaultReceipts) != 0 {
		t.Fatal("receipts retained after revoke")
	}
}
func TestStrictFaultPayload(t *testing.T) {
	f := newFaultTest(t)
	valid := pollBody(10)
	for _, key := range []string{"", ownerKey, "not-paired"} {
		f.call("/v1/poll", key, valid, 401)
	}
	f.call("/v1/poll", padKey, `{"version":32,"auto":true}`, 200)
	for _, change := range [][2]string{
		{`"auto":true,`, ""}, {`"auto":true`, `"auto":false`}, {`"auto":true`, `"auto":null`},
		{`"auto":true`, `"auto":"true"`}, {`"auto":true`, `"AUTO":true`},
		{`"auto":true`, `"auto":false,"auto":true`}, {`"auto":true`, `"auto":true,"note":"private"`},
		{`"fault":`, `"fault":null,"fault":`}, {`"nonce":`, `"path":"/private","nonce":`},
		{"000a", "000A"}, {"000a", "00a"}, {"000a", "0000a"}, {"000a", "_xyz"},
		{`"sdk":28`, `"sdk":18`}, {`"sdk":28`, `"sdk":201`}, {`"sdk":28,`, ""},
		{`"version":31`, `"version":0`}, {`"version":31`, `"version":1000001`},
		{`"version":32`, `"version":0`}, {`"version":31`, `"version":31,"id":1`},
		{`"PLAYER_ERROR":1,"STALL":2`, ""}, {`"STALL":2`, `"STALL":null`}, {`"STALL":2`, `"STALL":true`},
		{`"STALL":2`, `"STALL":-1`}, {`"STALL":2`, `"STALL":0`}, {`"STALL":2`, `"STALL":10000`},
		{`"STALL":2`, `"STALL":2.0`}, {`"STALL":2`, `"STALL":2e0`}, {`"STALL":2`, `"STALL":"private"`},
		{`"STALL":2`, `"STALL":1,"STALL":2`}, {`"STALL":2`, `"STALL":1,"ST\u0041LL":2`},
		{"STALL", "stall"}, {"STALL", "BOOT"}, {"STALL", "path"}, {"STALL", "__proto__"},
	} {
		bad := strings.Replace(valid, change[0], change[1], 1)
		if bad == valid {
			t.Fatal("bad test fixture")
		}
		f.call("/v1/poll", padKey, bad, 400)
	}
	for _, bad := range []string{valid + "{}", valid[:len(valid)-1], `{"version":32,"auto":true,"fault":null}`, `{"version":32,"auto":null}`} {
		f.call("/v1/poll", padKey, bad, 400)
	}
	f.call("/v1/poll", padKey, strings.Repeat("x", 4097), 413)
	if f.db.Seq != 2 || len(f.db.FaultReceipts) > 0 {
		t.Fatal("invalid data persisted")
	}
	all := strings.Replace(valid, `"STALL":2`, `"STALL":9999,"ART_ERROR":1,"CRASH":1,"FETCH_FAIL":2,"SEG_FAIL":3`, 1)
	f.call("/v1/poll", padKey, all, 200)
	if len(f.adminDevice(1)["faults"].([]any)[0].(obj)["counts"].(obj)) != 6 {
		t.Fatal("missing supported counts")
	}
}
func TestRollingLimitAndExpiry(t *testing.T) {
	f := newFaultTest(t)
	for n := 1; n <= 4; n++ {
		f.send(padKey, n)
	}
	f.reopen(f.path)
	f.unix += 59
	f.call("/v1/poll", padKey, pollBody(5), 429)
	f.send(padKey, 4)
	f.send(tvKey, 1)
	f.unix++
	f.send(padKey, 5)
	for n := 6; n <= 13; n++ {
		f.unix += 75
		f.send(padKey, n)
	}
	f.reopen(f.path)
	f.send(padKey, 1) // old receipt survives eviction
	history := f.adminDevice(1)["faults"].([]any)
	if len(history) != 12 || history[0].(obj)["id"] != float64(4) || history[11].(obj)["id"] != float64(16) {
		t.Fatal("wrong history limit or deduplication")
	}
	f.unix = 1800000000 + 7*86400 - 1
	if len(f.adminDevice(1)["faults"].([]any)) != 12 {
		t.Fatal("expired too early")
	}
	f.unix++
	f.expire(f.unix)
	f.reopen(f.path)
	if len(f.db.Devices[hash(padKey)].Faults) != 9 || len(f.db.FaultReceipts[1]) != 9 {
		t.Fatal("did not expire individual rows")
	}
	f.unix += 1000
	f.expire(f.unix)
	f.reopen(f.path)
	if len(f.db.FaultReceipts) > 0 || len(f.adminDevice(1)["faults"].([]any)) != 0 {
		t.Fatal("retained data beyond a week")
	}
}
func TestNoAckUntilCommitAndConcurrentRetry(t *testing.T) {
	f := newFaultTest(t)
	path := f.path
	f.path = filepath.Join(filepath.Dir(path), "absent", "db")
	f.call("/v1/poll", padKey, pollBody(3), 500)
	if f.db.Seq != 2 || f.adminDevice(1)["auto"] != nil {
		t.Fatal("failed commit was not rolled back")
	}
	f.path = path
	results := make(chan *httptest.ResponseRecorder, 10)
	for i := 0; i < cap(results); i++ {
		go func() { results <- recordHTTP(f.server, "/v1/poll", padKey, pollBody(3)) }()
	}
	for i := 0; i < cap(results); i++ {
		w := <-results
		if w.Code != 200 || !strings.Contains(w.Body.String(), fmt.Sprintf(`"accepted":"%032x"`, 3)) {
			t.Fatal("concurrent retry failed")
		}
	}
	f.reopen(path)
	if f.db.Seq != 3 || len(f.db.FaultReceipts[1]) != 1 || len(f.adminDevice(1)["faults"].([]any)) != 1 {
		t.Fatal("concurrent duplicates")
	}
}
