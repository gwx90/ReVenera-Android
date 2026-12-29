package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

const fid = "dddddddddddddddddddddd"
const syncEmpty = `{"registration":"dddddddddddddddddddddd","sources":{}}`
const legacySync = `{"registration":"dddddddddddddddddddddd","token":"xxxxxxxxxxxxxxxx","ids":["aaaaaaaaaaaaaaaaaaaaaaaa"]}`
const upBody = `{"registration":"dddddddddddddddddddddd","endpoint":"https://example.com:8443/token"}`

type fixture struct {
	*relay
	cert   tls.Certificate
	secret string
}

func newFixture(t *testing.T, project string) *fixture {
	t.Helper()
	db, cert, err := openStore(t.TempDir(), project)
	if err != nil {
		t.Fatal(err)
	}
	f := &fixture{relay: &relay{db: db, web: mockPush("1.1.1.1")}, cert: cert}
	f.secret = f.read(t).Secret
	return f
}

func (f *fixture) read(t *testing.T) *state {
	t.Helper()
	s, err := f.db.snapshot()
	if err != nil {
		t.Fatal(err)
	}
	return s
}
func (f *fixture) change(t *testing.T, fn func(*state)) {
	t.Helper()
	if err := f.db.update(func(s *state) bool { fn(s); return true }); err != nil {
		t.Fatal(err)
	}
}

func (f *fixture) request(method, path, raw string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, path, strings.NewReader(raw))
	req.Header.Set("Content-Type", "application/json; charset=utf-8")
	if path != "/v2/pair" {
		req.Header.Set("Authorization", "Bearer "+f.secret)
	}
	w := httptest.NewRecorder()
	f.ServeHTTP(w, req)
	return w
}

func (f *fixture) post(t *testing.T, path, raw string, code int) result {
	t.Helper()
	w := f.request("POST", path, raw)
	var response result
	if w.Code != code || w.Header().Get("Cache-Control") != "no-store" || json.Unmarshal(w.Body.Bytes(), &response) != nil || response == nil {
		t.Fatalf("%s: expected %d with JSON, got %d", path, code, w.Code)
	}
	return response
}

func (f *fixture) issue(t *testing.T) string {
	t.Helper()
	now := time.Now().Unix()
	inv, err := f.db.invite(f.cert, "127.0.0.1", "8787")
	if err != nil || len(inv) != 4 || inv["endpoint"] != "https://127.0.0.1:8787" || inv["pin"] != digest(f.cert.Certificate[0]) || inv["v"] != 1 {
		t.Fatal("bad invitation")
	}
	s := f.read(t)
	code := inv["code"].(string)
	if s.Expires < now+300 || s.Expires > time.Now().Unix()+300 || s.InviteHash != digest([]byte(code)) {
		t.Fatal("bad invite state")
	}
	return fmt.Sprintf(`{"code":%q}`, code)
}

func TestInviteRedeemAndRotate(t *testing.T) {
	f := newFixture(t, "")
	f.post(t, "/v2/pair", `{"code":null}`, 403)
	f.post(t, "/v2/pair", `{"code":"a","extra":true}`, 400)
	expired := f.issue(t)
	f.change(t, func(s *state) { s.Expires = time.Now().Unix() })
	f.post(t, "/v2/pair", expired, 403)
	replaced := f.issue(t)
	valid := f.issue(t)
	f.post(t, "/v2/pair", replaced, 403)
	p := f.post(t, "/v2/pair", valid, 200)
	if len(p) != 3 || p["vapid"] == nil || p["transport"] != "poll" || p["secret"] != f.secret {
		t.Fatal("pair shape")
	}
	f.post(t, "/v2/pair", valid, 403)
	f.post(t, "/v2/sync", syncEmpty, 200)
	conflict := f.issue(t)
	f.post(t, "/v2/pair", conflict, 409)
	f.post(t, "/v2/pair", conflict, 403)
	f.post(t, "/v2/push-endpoint", upBody, 200)
	pending := f.issue(t)
	t.Setenv("RELAY_DATA", f.db.dir)
	if err := run(t.Context(), []string{"unpair"}); err != nil {
		t.Fatal(err)
	}
	s := f.read(t)
	if s.Registration != "" || s.Endpoint.URL != "" || s.Secret == f.secret || s.InviteHash != "" {
		t.Fatal("device not revoked")
	}
	f.post(t, "/v2/pair", pending, 403)
	f.post(t, "/v2/sync", syncEmpty, 403)
	if f.post(t, "/v2/pair", f.issue(t), 200)["secret"] != s.Secret {
		t.Fatal("cannot pair after reset")
	}
}

func TestConcurrentSingleUse(t *testing.T) {
	f := newFixture(t, "")
	code := f.issue(t)
	var n atomic.Int32
	var wg sync.WaitGroup
	for range 8 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			switch f.request("POST", "/v2/pair", code).Code {
			case 200:
				n.Add(1)
			case 403:
			default:
				t.Error("unexpected redemption response")
			}
		}()
	}
	wg.Wait()
	if n.Load() != 1 {
		t.Fatal("invitation not single-use")
	}
}

func TestV1PrivateServerContract(t *testing.T) {
	f := newFixture(t, "test-123")
	p := f.post(t, "/v2/pair", f.issue(t), 200)
	if len(p) != 3 || p["project"] != "test-123" || p["transport"] != "fcm" || p["secret"] != f.secret {
		t.Fatal("fcm pair")
	}
	if f.post(t, "/v1/test", "{}", 409)["reason"] != "unavailable" {
		t.Fatal("unavailable channel must be distinguishable from cooldown")
	}
	f.post(t, "/v1/status", `{"q":1}`, 400)
	f.post(t, "/v1/unknown", "{}", 404)
	f.post(t, "/v2/push-endpoint", upBody, 404)
	if f.post(t, "/v1/sync", legacySync, 200)["active"] != float64(1) {
		t.Fatal("legacy sync")
	}
	f.fcm, _ = testFCMSender(t)
	var sent []string
	f.fcm.client.Transport = fcmTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.String() == fcmOAuthURL {
			return fcmReply(200, `{"access_token":"test","expires_in":3600}`)
		}
		var body struct {
			Message struct {
				FID  string
				Data map[string]string
			}
		}
		if json.NewDecoder(req.Body).Decode(&body) != nil || body.Message.FID != fid || len(body.Message.Data) != 4 {
			t.Fatal("bad FCM message")
		}
		if body.Message.Data["count"] != "0" {
			t.Fatal("session and preview must have count zero")
		}
		sent = append(sent, body.Message.Data["kind"])
		return fcmReply(200, `{"name":"id"}`)
	})
	f.fetch = func(context.Context, string, string, string) (int64, int) { return 0, 401 }
	if err := f.poll(t.Context(), 0); err != nil {
		t.Fatal(err)
	}
	if f.post(t, "/v1/sync", legacySync, 409)["expired"] != true {
		t.Fatal("expiry response")
	}
	const v2 = `{"registration":"dddddddddddddddddddddd","sources":{"picacg":{"ids":["aaaaaaaaaaaaaaaaaaaaaaaa"],"token":"xxxxxxxxxxxxxxxx"},"baihehui":{"ids":["1"],"token":""}}}`
	reply := f.post(t, "/v2/sync", v2, 200)
	if len(reply) != 2 || reply["active"] != float64(2) || reply["sources"].(map[string]any)["picacg"].(map[string]any)["expired"] != true {
		t.Fatal("FCM sync response")
	}
	status := f.post(t, "/v1/status", "{}", 200)
	exposed, _ := json.Marshal(status)
	if len(status) != 12 || status["expired"] != true || status["failed"] != float64(1) || status["lastError"] != float64(401) || bytes.Contains(exposed, []byte("xxxxxxxxxxxxxxxx")) || bytes.Contains(exposed, []byte(fid)) {
		t.Fatal("status fields")
	}
	f.post(t, "/v1/test", "{}", 202)
	if f.post(t, "/v1/test", "{}", 409)["reason"] != "rate_limited" {
		t.Fatal("missing cooldown reason")
	}
	if strings.Join(sent, ",") != "session_v1,follow_v1" {
		t.Fatal("wrong FCM messages")
	}
	reply = f.post(t, "/v2/sync", strings.Replace(v2, "xxxxxxxxxxxxxxxx", "yyyyyyyyyyyyyyyy", 1), 200)
	if reply["sources"].(map[string]any)["picacg"].(map[string]any)["expired"] != false {
		t.Fatal("new login did not clear expiration")
	}
	f.change(t, func(s *state) { s.Preview = 0 })
	f.fcm.client.Transport = fcmTransport(func(*http.Request) (*http.Response, error) { return fcmReply(500, "{}") })
	f.post(t, "/v1/test", "{}", 502)
	f.post(t, "/v1/unsubscribe", "{}", 200)
	if f.post(t, "/v1/test", "{}", 409)["reason"] != "unavailable" {
		t.Fatal("unavailable channel must be distinguishable from cooldown")
	}
	if f.post(t, "/v1/status", "{}", 200)["registered"] != false {
		t.Fatal("unsubscribe did not release device")
	}
}

func TestSyncShapeAuthAndQuota(t *testing.T) {
	f := newFixture(t, "")
	const route = "/v2/sync"
	for _, raw := range []string{
		"[]", "{}", "null", syncEmpty + "{}",
		strings.Replace(syncEmpty, `"sources":{}`, `"sources":null`, 1),
		strings.Replace(syncEmpty, `"sources":{}`, `"sources":{},"sources":{}`, 1),
		strings.Replace(syncEmpty, "registration", "Registration", 1),
		strings.Replace(syncEmpty, fid, fid[1:], 1),
		strings.Replace(syncEmpty, "{}", `{"jm":{"token":"","token":"","ids":["1"]}}`, 1),
		strings.Replace(syncEmpty, "{}", `{"jm":{"token":null,"ids":["1"]}}`, 1),
		strings.Replace(syncEmpty, "{}", `{"jm":{"token":"","ids":null}}`, 1),
		strings.Replace(syncEmpty, "{}", `{"jm":{"token":"","ids":["1","1"]}}`, 1),
		strings.Replace(syncEmpty, "{}", `{"other":{"token":"","ids":[]}}`, 1),
	} {
		f.post(t, route, raw, 400)
	}
	for i := range 4 {
		req := httptest.NewRequest("POST", route, strings.NewReader(syncEmpty))
		req.Header.Set("Authorization", "Bearer "+f.secret)
		req.Header.Set("Content-Type", "application/json")
		status := 403
		switch i {
		case 0:
			req.Header.Add("Authorization", "other")
		case 1:
			req.Header.Set("Authorization", "Bearer bad")
		case 2:
			req.Header.Set("Content-Type", "text/plain")
			status = 400
		case 3:
			req.TransferEncoding = []string{"chunked"}
			status = 400
		}
		w := httptest.NewRecorder()
		f.ServeHTTP(w, req)
		if w.Code != status {
			t.Fatal("headers", i, w.Code)
		}
	}
	var ids []string
	for i := range 500 {
		ids = append(ids, fmt.Sprintf("%0150d", i))
	}
	sources := result{"copy_manga": result{"ids": ids, "token": ""}}
	body := result{"registration": fid, "sources": sources}
	raw, _ := json.Marshal(body)
	padded := string(raw) + strings.Repeat(" ", 98304-len(raw))
	f.post(t, route, padded+" ", 400)
	if f.post(t, route, padded, 200)["active"] != float64(500) {
		t.Fatal("quota")
	}
	sources["jm"] = result{"ids": []string{"1"}, "token": ""}
	raw, _ = json.Marshal(body)
	f.post(t, route, string(raw), 400)
	f.post(t, route, strings.ReplaceAll(syncEmpty, fid, strings.Repeat("a", 22)), 409)
	f.post(t, route, syncEmpty, 200)
	if s := f.read(t); len(s.Sources) > 0 || s.Registration != fid {
		t.Fatal("empty list must preserve binding")
	}
}

func TestEndpointAndFallback(t *testing.T) {
	f := newFixture(t, "")
	const route = "/v2/push-endpoint"
	f.post(t, route, upBody, 409)
	f.post(t, "/v2/sync", syncEmpty, 200)
	f.post(t, route, strings.Replace(upBody, fid, strings.Repeat("a", 22), 1), 409)
	f.post(t, route, strings.Replace(upBody, "example.com", "127.0.0.1", 1), 400)
	f.post(t, route, strings.Replace(upBody, "}", `,"auth":"bad"}`, 1), 400)
	f.post(t, route, upBody, 200)
	if f.read(t).Endpoint.URL == "" {
		t.Fatal("missing endpoint")
	}
	if f.request("DELETE", route, strings.Replace(upBody, "token", "old", 1)).Code != 200 || f.read(t).Endpoint.URL == "" {
		t.Fatal("stale delete")
	}
	if f.request("DELETE", route, upBody).Code != 200 || f.read(t).Endpoint.URL != "" {
		t.Fatal("remove")
	}
	f.post(t, route, upBody, 200)
	f.web.PlainHost = ""
	f.post(t, route, upBody, 501)
	if f.read(t).Endpoint.URL != "" {
		t.Fatal("fallback retained stale target")
	}
}

func TestStateVolumeAndLocking(t *testing.T) {
	f := newFixture(t, "")
	db, cert, err := openStore(f.db.dir, "")
	if err != nil || !bytes.Equal(f.cert.Certificate[0], cert.Certificate[0]) {
		t.Fatal("TLS identity changed")
	}
	if _, _, err = openStore(f.db.dir, "another-project"); err == nil {
		t.Fatal("volume crossed projects")
	}
	var wg sync.WaitGroup
	for i := range 20 {
		wg.Add(1)
		go func(db *store) {
			defer wg.Done()
			if err := db.update(func(s *state) bool { s.NextJob++; return true }); err != nil {
				t.Error(err)
			}
		}([]*store{db, f.db}[i%2])
	}
	wg.Wait()
	if f.read(t).NextJob != 20 {
		t.Fatal("lost write")
	}
	for _, name := range []string{"identity.pem", "state.json", "state.lock"} {
		info, err := os.Stat(filepath.Join(db.dir, name))
		if err != nil || info.Mode().Perm() != 0600 {
			t.Fatal("unsafe file", name)
		}
	}
	if matches, _ := filepath.Glob(filepath.Join(db.dir, ".new-*")); len(matches) != 0 {
		t.Fatal("temp leak")
	}
}

func TestAndroidHMACVector(t *testing.T) {
	msg := message(strings.Repeat("ab", 32), "follow_v1", fmt.Sprintf("%032x", 1), 3)
	if msg["signature"] != "bef35562a1b3084fec56b2e554c385fa9e7683cb2c54154dea6c4793e8770276" || msg["count"] != "3" || len(msg) != 4 {
		t.Fatal("Android HMAC vector")
	}
}

func TestMissingIdentityDoesNotReplacePin(t *testing.T) {
	f := newFixture(t, "")
	f.post(t, "/v2/sync", syncEmpty, 200)
	file := filepath.Join(f.db.dir, "identity.pem")
	if err := os.Remove(file); err != nil {
		t.Fatal(err)
	}
	if _, _, err := openStore(f.db.dir, ""); err == nil {
		t.Fatal("silently replaced a paired TLS identity")
	}
	if _, err := os.Stat(file); !os.IsNotExist(err) || f.read(t).Registration != fid {
		t.Fatal("modified incomplete volume")
	}
}
