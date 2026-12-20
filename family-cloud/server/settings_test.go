package main

import (
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestExplicitSettings(t *testing.T) {
	values := map[string]string{}
	get := func(k string) string { return values[k] }
	if _, err := readSettings(get); err == nil {
		t.Fatal("missing configuration accepted")
	}
	values["YY_LISTEN"] = net.JoinHostPort(net.IPv6loopback.String(), "9443")
	values["YY_ROOT"] = t.TempDir()
	values["YY_STATE_DIR"] = t.TempDir()
	values["YY_PREFIX"] = "/family/test"
	cfg, err := readSettings(get)
	if err != nil {
		t.Fatal(err)
	}
	for _, pair := range [][2]string{
		{"YY_LISTEN", ":9443"}, {"YY_LISTEN", "server:443"}, {"YY_LISTEN", "[::1]:0"},
		{"YY_ROOT", "."}, {"YY_STATE_DIR", ""}, {"YY_PREFIX", "/../secret"}, {"YY_PREFIX", "/family/"},
	} {
		old := values[pair[0]]
		values[pair[0]] = pair[1]
		if _, err := readSettings(get); err == nil {
			t.Fatalf("accepted invalid %s", pair[0])
		}
		values[pair[0]] = old
	}
	f := newFaultTest(t)
	handler := http.StripPrefix(cfg.prefix, f.server)
	for path, want := range map[string]int{"/health": 404, "/family/test/health": 200} {
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, httptest.NewRequest("GET", path, nil))
		if w.Code != want {
			t.Fatalf("invalid prefix handling: %d", w.Code)
		}
	}
	f.call("/admin/state", ownerKey, "{}", http.StatusMethodNotAllowed)
}
