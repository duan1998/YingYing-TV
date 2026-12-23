package main

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

func TestHousehold(t *testing.T) {
	root := t.TempDir()
	owner := "test admin only"
	s, err := load(filepath.Join(root, "db.json"), root, hash(owner))
	if err != nil {
		t.Fatal(err)
	}
	now := int64(1800000000)
	s.now = func() int64 { return now }
	call := func(url, key, raw string, status int) obj {
		method := "POST"
		if raw == "" {
			method = "GET"
		}
		r := httptest.NewRequest(method, url, strings.NewReader(raw))
		r.Header.Set("Content-Type", "application/json")
		r.Header.Set("Authorization", "Bearer "+key)
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		if w.Code != status {
			t.Fatalf("%s got %d expected %d", url, w.Code, status)
		}
		out := obj{}
		if raw == "" && url == "/v1/apk" && status == 200 {
			if w.Body.String() != "sample" {
				t.Fatal("binary")
			}
			return out
		}
		if json.Unmarshal(w.Body.Bytes(), &out) != nil {
			t.Fatal("json")
		}
		return out
	}
	invite := func() string { return call("/admin/invite", owner, "{\"member\":\"组员\"}", 200)["code"].(string) }
	pair := func(c string, n int) obj { return call("/v1/pair", "", "{\"code\":\""+c+"\",\"version\":25}", n) }
	call("/admin/state", "", "", 401)
	call("/v1/apk", owner, "", 401)
	code := invite()
	now += 600
	pair(code, 403)
	code = invite()
	a := pair(code, 200)["token"].(string)
	pair(code, 403)
	b := pair(invite(), 200)["token"].(string)
	call("/admin/state", a, "", 401)
	call("/v1/apk", a, "", 404)
	mock := release{25, "1.0.15", hash("sample"), 6}
	v, _ := json.Marshal(mock)
	os.WriteFile(filepath.Join(root, mock.Hash+".apk"), []byte("sample"), 0600)
	os.WriteFile(filepath.Join(root, "current.json"), v, 0600)
	call("/v1/apk", a, "", 200)
	call("/admin/request", owner, "{\"id\":1,\"action\":\"shell\"}", 400)
	call("/admin/request", owner, "{\"id\":1,\"action\":\"diagnose\"}", 200)
	call("/admin/request", owner, "{\"id\":1,\"action\":\"refresh\"}", 409)
	poll := "{\"version\":25}"
	if call("/v1/poll", b, poll, 200)["request"] != nil {
		t.Fatal("wrong target")
	}
	if call("/v1/poll", a, poll, 200)["request"] == nil {
		t.Fatal("missing request")
	}
	body := "{\"requestId\":3,\"sdk\":28,\"errors\":1,\"width\":1920,\"height\":1080,\"events\":[{\"event\":\"STALL\",\"a\":1,\"b\":1,\"c\":1,\"d\":1}]}"
	call("/v1/report", a, strings.Replace(body, "STALL", "private", 1), 400)
	call("/v1/report", a, strings.Replace(body, "\"sdk\"", "\"url\":\"private\",\"sdk\"", 1), 400)
	call("/v1/report", b, body, 409)
	call("/v1/report", a, body, 200)
	call("/v1/ack", a, "{\"id\":3}", 200)
	call("/v1/ack", a, "{\"id\":3}", 409)
	call("/v1/report", a, body, 409)
	call("/admin/notice", owner, "{\"text\":\"更新了\"}", 200)
	if call("/v1/poll", b, poll, 200)["notice"] == nil {
		t.Fatal("notice")
	}
	call("/admin/notice", owner, "{\"text\":\"\"}", 200)
	data, _ := json.Marshal(call("/admin/state", owner, "", 200))
	if strings.Contains(string(data), a) || strings.Contains(string(data), hash(a)) || strings.Contains(string(data), "private") {
		t.Fatal("privacy")
	}
	disk, _ := os.ReadFile(s.path)
	if strings.Contains(string(disk), a) {
		t.Fatal("plain token persisted")
	}
	s, err = load(s.path, root, hash(owner))
	if err != nil {
		t.Fatal(err)
	}
	s.now = func() int64 { return now }
	call("/v1/poll", a, poll, 200)
	call("/admin/request", owner, "{\"id\":1,\"action\":\"refresh\"}", 200)
	now += 1801
	call("/v1/ack", a, "{\"id\":5}", 409)
	call("/admin/revoke", owner, "{\"id\":1}", 200)
	call("/v1/poll", a, poll, 401)
	call("/v1/apk", a, "", 401)
	call("/v1/poll", b, poll, 200)
	for i := 0; i < 8; i++ {
		pair("12345678", 403)
	}
	pair("12345678", 429)
}
func TestOneUse(t *testing.T) {
	s, _ := load(filepath.Join(t.TempDir(), "test"), "", hash("test"))
	s.invites["01000123"] = invite{member: "test", until: s.now() + 500}
	var wg sync.WaitGroup
	results := make(chan int, 6)
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			w := httptest.NewRecorder()
			r := httptest.NewRequest("POST", "/v1/pair", strings.NewReader("{\"code\":\"01000123\",\"version\":25}"))
			r.Header.Set("Content-Type", "application/json")
			s.ServeHTTP(w, r)
			results <- w.Code
		}()
	}
	wg.Wait()
	close(results)
	ok := 0
	for code := range results {
		if code == 200 {
			ok++
		}
	}
	if ok != 1 {
		t.Fatal("bad redemption count")
	}
}
