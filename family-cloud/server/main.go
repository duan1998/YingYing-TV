// YYTV's single-household control service. It never executes remote commands,
// receives a Baidu session, fetches media URLs, or accepts APK uploads via HTTP.
package main

import (
	"bytes"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"
)

type obj = map[string]any
type event struct {
	Event string `json:"event"`
	A     int32  `json:"a"`
	B     int32  `json:"b"`
	C     int32  `json:"c"`
	D     int32  `json:"d"`
}
type report struct {
	ID     int64   `json:"requestId"`
	SDK    int     `json:"sdk"`
	Width  int     `json:"width"`
	Height int     `json:"height"`
	Errors int     `json:"errors"`
	Events []event `json:"events"`
}
type request struct {
	ID      int64  `json:"id"`
	Action  string `json:"action"`
	Expires int64  `json:"expires"`
}
type device struct {
	ID       int64        `json:"id"`
	Member   string       `json:"member"`
	Profile  int64        `json:"profile"` // zero on ordinary pairings, including older state files
	Version  int          `json:"version"`
	Seen     int64        `json:"seen"`
	Request  *request     `json:"request"`
	Report   *report      `json:"report"`
	Reported int64        `json:"reported"`
	Auto     *bool        `json:"auto,omitempty"`
	Faults   []faultBatch `json:"faults"`
}
type notice struct {
	ID   int64  `json:"id"`
	Text string `json:"text"`
}
type release struct {
	Code int    `json:"code"`
	Name string `json:"name"`
	Hash string `json:"sha256"`
	Size int64  `json:"size"`
}
type state struct {
	Seq       int64
	Devices   map[string]*device // key = SHA256 of a randomly issued bearer, never serialized to clients
	Notice    *notice
	LastBatch string

	// Private idempotency data is never part of a device or any API response.
	FaultReceipts map[int64][]faultReceipt `json:",omitempty"`
	Watch         map[int64][]watchItem    `json:",omitempty"` // never part of the admin device list
}
type invite struct {
	member  string
	until   int64
	kin     bool
	profile int64 // allocated on the first successful redemption, or taken from an existing device
	uses    int
}
type server struct {
	mu               sync.Mutex
	db               state
	path, dir, owner string
	invites          map[string]invite // wiped on restart
	limits           map[string]int
	minute           int64
	now              func() int64
}

var validHash = regexp.MustCompile("^[a-f0-9]{64}$")
var digits = regexp.MustCompile("^[0-9]{8}$")
var versionName = regexp.MustCompile("^[0-9]+[.][0-9]+[.][0-9]+$")
var events = regexp.MustCompile("^(BOOT|OPEN|PLAYLIST|FETCH_FAIL|SEG_START|SEG_HTTP|SEG_RETRY|SEG_FAIL|SEG_OK|SEG_CLOSE|PREPARED|FRAME|PLAYER_ERROR|STALL|FALLBACK|STOP|PAIR_READY|PAIR_ERROR|PAIR_OK|CRASH|IDLE)$")

func validText(s string, n int) bool {
	return strings.TrimSpace(s) != "" && utf8.RuneCountInString(s) <= n && !hasControl(s)
}
func hasControl(s string) bool {
	return strings.ContainsFunc(s, func(r rune) bool { return unicode.IsControl(r) || unicode.Is(unicode.Cf, r) })
}
func hash(s string) string { a := sha256.Sum256([]byte(s)); return hex.EncodeToString(a[:]) }
func load(path, dir, owner string) (*server, error) {
	if !validHash.MatchString(owner) {
		return nil, errors.New("invalid administrator configuration")
	}
	s := &server{path: path, dir: dir, owner: owner, invites: map[string]invite{}, limits: map[string]int{}, now: func() int64 { return time.Now().Unix() }}
	s.db.Devices = map[string]*device{}
	b, e := os.ReadFile(path)
	if e == nil {
		if json.Unmarshal(b, &s.db) != nil || s.db.Devices == nil {
			return nil, errors.New("invalid state")
		}
	} else if !os.IsNotExist(e) {
		return nil, e
	}
	for _, d := range s.db.Devices {
		if d == nil {
			return nil, errors.New("invalid device")
		}
		if d.Faults == nil {
			d.Faults = []faultBatch{}
		}
	}
	if !s.db.validWatch() {
		return nil, errors.New("invalid watch state")
	}
	return s, nil
}
func (s *server) save() error {
	b, e := json.Marshal(s.db)
	if e != nil {
		return e
	}
	f, e := os.CreateTemp(filepath.Dir(s.path), ".pending")
	if e != nil {
		return e
	}
	defer os.Remove(f.Name())
	_, e = f.Write(b)
	if e == nil {
		e = f.Sync()
	}
	ce := f.Close()
	if e != nil {
		return e
	}
	if ce != nil {
		return ce
	}
	return os.Rename(f.Name(), s.path)
}
func (s *server) release() *release {
	var v release
	b, e := os.ReadFile(filepath.Join(s.dir, "current.json"))
	if e != nil || json.Unmarshal(b, &v) != nil || v.Code < 1 || !versionName.MatchString(v.Name) || len(v.Name) > 32 || !validHash.MatchString(v.Hash) || v.Size <= 0 || v.Size > 32<<20 {
		return nil
	}
	st, e := os.Stat(filepath.Join(s.dir, v.Hash+".apk"))
	if e != nil || !st.Mode().IsRegular() || st.Size() != v.Size {
		return nil
	}
	return &v
}
func (s *server) allow(k string, max int) bool {
	if len(s.limits) > 2048 {
		return false
	}
	s.limits[k]++
	return s.limits[k] <= max
}
func (s *server) next() int64 { s.db.Seq++; return s.db.Seq }
func reply(w http.ResponseWriter, status int, body any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(body)
}
func fail(w http.ResponseWriter, code int) { reply(w, code, obj{"error": http.StatusText(code)}) }
func parse(b []byte, out any) bool {
	if len(b) == 0 || b[0] != '{' || !utf8.Valid(b) {
		return false
	}
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	return d.Decode(out) == nil && d.Decode(&struct{}{}) == io.EOF
}

// Persist expiry even when every TV has gone offline.
func (s *server) expire(now int64) {
	dirty := false
	for _, d := range s.db.Devices {
		if d.Request != nil && d.Request.Expires <= now {
			d.Request = nil
			dirty = true
		}
		if d.Reported > 0 && now-d.Reported >= 7*86400 {
			d.Report = nil
			d.Reported = 0
			dirty = true
		}
		if s.db.expireFaults(d, now) {
			dirty = true
		}
	}
	if dirty && s.save() != nil {
		log.Print("expiry persistence failed")
	}
}
func (s *server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	path := r.URL.Path
	if r.URL.RawQuery != "" || r.URL.RawPath != "" {
		fail(w, 400)
		return
	}
	if path == "/health" && r.Method == "GET" {
		reply(w, 200, obj{"ok": true})
		return
	}
	readOnly := path == "/admin/state" || path == "/v1/apk"
	if (readOnly && r.Method != "GET") || (!readOnly && r.Method != "POST") {
		fail(w, 405)
		return
	}
	ip, _, _ := net.SplitHostPort(r.RemoteAddr)
	if ip == "127.0.0.1" && r.TLS == nil && net.ParseIP(r.Header.Get("X-Real-IP")) != nil {
		ip = r.Header.Get("X-Real-IP")
	}
	var body []byte
	if r.Method == "POST" {
		if strings.TrimSpace(strings.Split(strings.ToLower(r.Header.Get("Content-Type")), ";")[0]) != "application/json" {
			fail(w, 415)
			return
		}
		var e error
		limit := int64(4096)
		body, e = io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
		if e != nil {
			fail(w, 413)
			return
		}
		body = bytes.TrimSpace(body)
	}
	auth := r.Header.Get("Authorization")
	token := ""
	if strings.HasPrefix(auth, "Bearer ") && len(auth) < 180 {
		token = strings.TrimPrefix(auth, "Bearer ")
	}
	key := hash(token)
	s.mu.Lock()
	locked := true
	defer func() {
		if locked {
			s.mu.Unlock()
		}
	}()
	now := s.now()
	if s.minute != now/60 {
		s.minute = now / 60
		s.limits = map[string]int{}
	}
	if !s.allow("ip:"+ip, 120) {
		fail(w, 429)
		return
	}
	admin := strings.HasPrefix(path, "/admin/")
	dev := s.db.Devices[key]
	if admin {
		if token == "" || subtle.ConstantTimeCompare([]byte(key), []byte(s.owner)) != 1 {
			fail(w, 401)
			return
		}
	} else if path != "/v1/pair" && (dev == nil || token == "") {
		fail(w, 401)
		return
	}
	for k, t := range s.invites {
		if t.until <= now || t.until > now+inviteTTL {
			delete(s.invites, k)
		}
	}
	s.expire(now)
	if path == "/v1/apk" {
		if !s.allow("apk:"+key, 4) {
			fail(w, 429)
			return
		}
		v := s.release()
		if v == nil {
			fail(w, 404)
			return
		}
		f, e := os.Open(filepath.Join(s.dir, v.Hash+".apk"))
		if e != nil {
			fail(w, 404)
			return
		}
		defer f.Close()
		locked = false
		s.mu.Unlock()
		w.Header().Set("Content-Type", "application/vnd.android.package-archive")
		w.Header().Set("Content-Length", fmt.Sprint(v.Size))
		io.CopyN(w, f, v.Size)
		return
	}
	before, _ := json.Marshal(s.db)
	output := obj{"ok": true}
	persist := true
	// Invitations only live in memory. Apply changes to them after the
	// corresponding device has been durably enrolled or revoked.
	var afterCommit func()
	switch path {
	case "/admin/state":
		devices := make([]*device, 0, len(s.db.Devices))
		for _, d := range s.db.Devices {
			devices = append(devices, d)
		}
		output = obj{"devices": devices, "notice": s.db.Notice, "release": s.release(), "supportsFaults": true, "supportsWatch": true}
		persist = false
	case "/admin/invite":
		var member string
		var kin bool
		var reuse *int64
		if !exactObject(body, obj{"member": &member, "kin": &kin, "reuse": &reuse}) ||
			!validText(member, 12) || (reuse != nil && (!kin || *reuse < 1)) {
			fail(w, 400)
			return
		}
		next := invite{member: strings.TrimSpace(member), until: now + inviteTTL, kin: kin}
		if reuse != nil {
			for _, d := range s.db.Devices {
				if d.ID == *reuse {
					next.profile = d.Profile
					break
				}
			}
			if next.profile == 0 || s.db.profileSize(next.profile) >= kinLimit {
				fail(w, 409)
				return
			}
		}
		if len(s.db.Devices) >= 24 || len(s.invites) >= 16 {
			fail(w, 409)
			return
		}
		var code string
		for {
			n, e := rand.Int(rand.Reader, big.NewInt(100000000))
			if e != nil {
				fail(w, 500)
				return
			}
			code = fmt.Sprintf("%08d", n.Int64())
			if _, found := s.invites[code]; !found {
				break
			}
		}
		for k, inv := range s.invites {
			if inv.member == next.member || (next.profile != 0 && inv.profile == next.profile) {
				delete(s.invites, k)
			}
		}
		s.invites[code] = next
		output = obj{"code": code, "expires": next.until}
		persist = false
	case "/admin/request", "/admin/revoke":
		var a struct {
			ID     int64
			Action string
		}
		if !parse(body, &a) || a.ID < 1 {
			fail(w, 400)
			return
		}
		var target *device
		var k string
		for h, d := range s.db.Devices {
			if a.ID == d.ID {
				target = d
				k = h
				break
			}
		}
		if target == nil {
			fail(w, 404)
			return
		}
		if path == "/admin/revoke" {
			delete(s.db.FaultReceipts, target.ID)
			delete(s.db.Devices, k)
			if profile := target.Profile; profile > 0 && s.db.profileSize(profile) == 0 {
				delete(s.db.Watch, profile)
				afterCommit = func() { s.closeProfileInvites(profile) }
			}
		} else {
			if a.Action != "diagnose" && a.Action != "refresh" {
				fail(w, 400)
				return
			}
			if target.Request != nil {
				fail(w, 409)
				return
			}
			target.Request = &request{s.next(), a.Action, now + 1800}
		}
	case "/admin/notice":
		var a struct {
			Text  *string
			Batch string
		}
		if !parse(body, &a) || a.Text == nil || (*a.Text != "" && !validText(*a.Text, 80)) || (a.Batch != "" && !validHash.MatchString(a.Batch)) {
			fail(w, 400)
			return
		}
		if a.Batch != "" && s.db.LastBatch == a.Batch {
			persist = false
			break
		}
		if a.Batch != "" {
			s.db.LastBatch = a.Batch
		}
		if *a.Text == "" {
			s.db.Notice = nil
		} else {
			s.db.Notice = &notice{s.next(), *a.Text}
		}
	case "/v1/pair":
		if !s.allow("pair:"+ip, 8) || !s.allow("pair", 32) {
			fail(w, 429)
			return
		}
		var code string
		var version int
		var watch *bool
		var kinOnly bool
		if !exactObject(body, obj{"code": &code, "version": &version, "watch": &watch, "kinOnly": &kinOnly}) ||
			!digits.MatchString(code) || version < 1 || version > 1000000 {
			fail(w, 400)
			return
		}
		inv, ok := s.invites[code]
		// 1.0.25 must pair before it can receive the watch-aware upgrade.
		canWatch := (watch != nil && *watch) || (watch == nil && version == 35)
		if !ok || (inv.kin && !canWatch) || (!inv.kin && kinOnly) {
			fail(w, 403)
			return
		}
		if inv.profile > 0 {
			size := s.db.profileSize(inv.profile)
			if size == 0 || size >= kinLimit {
				fail(w, 403)
				return
			}
		}
		if len(s.db.Devices) >= 24 {
			fail(w, 409)
			return
		}
		raw := make([]byte, 32)
		if _, e := rand.Read(raw); e != nil {
			fail(w, 500)
			return
		}
		tok := base64.RawURLEncoding.EncodeToString(raw)
		d := &device{ID: s.next(), Member: inv.member, Version: version, Seen: now, Faults: []faultBatch{}}
		if inv.kin {
			if inv.profile == 0 {
				inv.profile = d.ID
			}
			d.Profile = inv.profile
			inv.uses++
		}
		s.db.Devices[hash(tok)] = d
		afterCommit = func() {
			if inv.kin && inv.uses < kinLimit && s.db.profileSize(inv.profile) < kinLimit {
				s.invites[code] = inv
			} else {
				delete(s.invites, code)
			}
		}
		output = obj{"token": tok, "member": inv.member, "profile": d.Profile}
	case "/v1/poll":
		var status int
		output, persist, status = s.watchPoll(dev, body, now)
		if status == 0 {
			output, persist, status = s.poll(dev, body, now)
			if status == http.StatusOK {
				output["supportsWatch"] = true
				output["profile"] = dev.Profile
			}
		}
		if status != http.StatusOK {
			fail(w, status)
			return
		}
	case "/v1/report":
		var a report
		if !parse(body, &a) || a.SDK < 19 || a.SDK > 200 || a.Width <= 0 || a.Height <= 0 || a.Width > 32768 || a.Height > 32768 || a.Errors < 0 || a.Errors > 1000000 || len(a.Events) > 24 {
			fail(w, 400)
			return
		}
		if dev.Request == nil || dev.Request.ID != a.ID || dev.Request.Action != "diagnose" {
			fail(w, 409)
			return
		}
		for _, v := range a.Events {
			if !events.MatchString(v.Event) {
				fail(w, 400)
				return
			}
		}
		dev.Report = &a
		dev.Reported = now
	case "/v1/ack":
		var a struct{ ID int64 }
		if !parse(body, &a) || dev.Request == nil || dev.Request.ID != a.ID {
			fail(w, 409)
			return
		}
		dev.Request = nil
	default:
		fail(w, 404)
		return
	}
	if persist {
		if e := s.save(); e != nil {
			s.db = state{}
			json.Unmarshal(before, &s.db)
			fail(w, 500)
			return
		}
	}
	if afterCommit != nil {
		afterCommit()
	}
	// Detach the response before releasing the lock. Never serialize the token index.
	data, _ := json.Marshal(output)
	locked = false
	s.mu.Unlock()
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Write(data)
}

type settings struct {
	listen, root, stateDir, prefix string
}

func readSettings(getenv func(string) string) (settings, error) {
	c := settings{
		listen: getenv("YY_LISTEN"), root: getenv("YY_ROOT"),
		stateDir: getenv("YY_STATE_DIR"), prefix: getenv("YY_PREFIX"),
	}
	host, rawPort, err := net.SplitHostPort(c.listen)
	port, portErr := strconv.ParseUint(rawPort, 10, 16)
	if err != nil || portErr != nil || port == 0 || net.ParseIP(host) == nil ||
		!filepath.IsAbs(c.root) || !filepath.IsAbs(c.stateDir) ||
		!regexp.MustCompile("^(/[a-zA-Z0-9_-]+)*$").MatchString(c.prefix) {
		return settings{}, errors.New("configure YY_LISTEN, YY_ROOT, YY_STATE_DIR and optional YY_PREFIX")
	}
	return c, nil
}

func main() {
	config, e := readSettings(os.Getenv)
	if e != nil {
		log.Fatal(e)
	}
	owner, e := os.ReadFile(filepath.Join(config.root, "owner.sha256"))
	if e != nil {
		log.Fatal("missing administrator digest")
	}
	info, e := os.Stat(config.stateDir)
	if e != nil || !info.IsDir() {
		log.Fatal("missing state directory")
	}
	s, e := load(filepath.Join(config.stateDir, "state.json"), filepath.Join(config.root, "release"), strings.TrimSpace(string(owner)))
	if e != nil {
		log.Fatal("invalid state or administrator digest")
	}
	go func() {
		for {
			s.mu.Lock()
			s.expire(s.now())
			s.mu.Unlock()
			time.Sleep(5 * time.Minute)
		}
	}()
	h := &http.Server{
		Addr: config.listen, Handler: http.StripPrefix(config.prefix, s),
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second,
		WriteTimeout: 90 * time.Second, IdleTimeout: 15 * time.Second,
		MaxHeaderBytes: 8192, ErrorLog: log.New(io.Discard, "", 0),
		TLSConfig: &tls.Config{MinVersion: tls.VersionTLS12},
	}
	if h.ListenAndServeTLS(filepath.Join(config.root, "tls", "cert.pem"), filepath.Join(config.root, "tls", "key.pem")) != nil {
		log.Fatal("failed to serve HTTPS; check TLS files and listen settings")
	}
}
