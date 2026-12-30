package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestMain(m *testing.M) {
	if len(os.Args) == 2 && os.Args[1] == "--sandbox" {
		os.Exit(sandboxMain())
	}
	if len(os.Args) == 2 && os.Args[1] == "--sandbox-server" {
		main()
		return
	}
	os.Exit(m.Run())
}

const dynamicPath = "/v2/dynamic-sync"
const demoJS = `class Demo extends ComicSource {
 key="demo"; version="1.0.0";
 comic={loadInfo:async id=>{
  for (const name of ["require","process","Deno","os","std","WebSocket","XMLHttpRequest"]) {
    if (typeof globalThis[name]!=="undefined") throw Error("unexpected host")
  }
  const result=await Network.get("https://example.com/"+id)
  if(result.status!==200)throw Error("bad status")
  const doc=new HtmlDocument(result.body)
  return {updateTime:doc.querySelector("h1").text}
 }}
}`

func snapshotRequest(rev int, entry string) string {
	return fmt.Sprintf(`{"registration":%q,"revision":%d,"entries":[%s]}`, fid, rev, entry)
}

func installPolicy(t *testing.T, f *fixture, key, version, js, host string) string {
	t.Helper()
	f.trustedDir = t.TempDir()
	hash := digest([]byte(js))
	manifest := fmt.Sprintf(`{%q:{"version":%q,"sha256":%q,"hosts":[%q]}}`, key, version, hash, host)
	for name, data := range map[string]string{"manifest.json": manifest, key + ".js": js} {
		if err := os.WriteFile(filepath.Join(f.trustedDir, name), []byte(data), 0600); err != nil {
			t.Fatal(err)
		}
	}
	return fmt.Sprintf(`{"key":%q,"version":%q,"sha256":%q,"ids":["book"]}`, key, version, hash)
}

func TestDynamicContract(t *testing.T) {
	f := newFixture(t, "")
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	f.post(t, "/v2/sync", five, 200)
	req := snapshotRequest(1, entry)
	for _, bad := range []string{entry + "," + entry, strings.Replace(entry, "book", "../bad", 1), strings.Replace(entry, "demo", "jm", 1), strings.Replace(entry, "book", "https://example.com", 1), strings.Replace(entry, "{", `{"js":"x",`, 1), strings.Replace(entry, "{", `{"url":"https://example.com",`, 1)} {
		f.post(t, dynamicPath, snapshotRequest(1, bad), 400)
	}
	f.post(t, dynamicPath, req, 200)
	before := f.read(t).NextJob
	f.post(t, dynamicPath, req, 200)
	f.post(t, dynamicPath, snapshotRequest(1, ""), 409)
	f.post(t, "/v2/sync", five, 200)
	s := f.read(t)
	if len(s.Sources) != 5 || len(s.Dynamic) != 1 || s.NextJob != before {
		t.Fatal("clobber or replay")
	}
	f.change(t, func(s *state) {
		b := s.Dynamic["demo"].Books["book"]
		b.Pending = "queued"
		s.Outbox["queued"] = event{}
	})
	f.post(t, dynamicPath, snapshotRequest(2, ""), 200)
	f.post(t, dynamicPath, req, 409)
	s = f.read(t)
	if len(s.Dynamic) != 0 || len(s.Outbox) != 0 || len(s.Sources) != 5 || s.DynamicRevision != 2 {
		t.Fatal("revoke")
	}
	f.post(t, dynamicPath, snapshotRequest(3, entry), 200)
	f.post(t, "/v1/unsubscribe", "{}", 200)
	f.post(t, dynamicPath, snapshotRequest(3, entry), 409)
	if s = f.read(t); len(s.Dynamic)+len(s.Sources) != 0 {
		t.Fatal("unsubscribe")
	}
	f.post(t, dynamicPath, snapshotRequest(4, entry), 200)
	f.change(t, func(s *state) { s.unpair() })
	if s = f.read(t); len(s.Dynamic) != 0 || s.DynamicRevision != 0 {
		t.Fatal("unpair")
	}
	f.post(t, dynamicPath, req, 403)
}

func TestDynamicFailureRequiresEveryBookToFail(t *testing.T) {
	f := newFixture(t, "")
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	entry = strings.Replace(entry, `["book"]`, `["book","broken"]`, 1)
	f.post(t, dynamicPath, snapshotRequest(1, entry), 200)

	const start = 1700000000
	record := func(now int64, status int, marker string) {
		t.Helper()
		f.change(t, func(s *state) {
			jobs := s.jobs(now)
			if len(jobs) != 2 {
				t.Fatal("expected both books due", jobs)
			}
			for _, j := range jobs {
				code := status
				if j.id == "broken" {
					code = 503
				}
				if !j.record(s, now, 0, code, "", marker) {
					t.Fatal("record rejected", j.id)
				}
			}
		})
	}
	record(start, 200, "first")
	const updated = start + interval
	record(updated, 200, "second")
	for _, revision := range []int{1, 2} {
		reply := f.post(t, dynamicPath, snapshotRequest(revision, entry), 200)
		accepted := reply["accepted"].([]any)
		if len(accepted) != 1 || accepted[0] != "demo" || len(reply["issues"].(map[string]any)) != 0 {
			t.Fatal("single failure rejected source", reply)
		}
		changes := reply["changes"].(map[string]any)["demo"].(map[string]any)
		books := f.read(t).Dynamic["demo"].Books
		if len(changes) != 1 || changes["book"] != float64(updated) || books["book"].Marker != "second" ||
			books["broken"].Failure == nil || books["broken"].Due != updated+retry {
			t.Fatal("lost update, baseline or retry", reply)
		}
	}
	record(updated+interval, 503, "")
	reply := f.post(t, dynamicPath, snapshotRequest(3, entry), 200)
	if reply["issues"].(map[string]any)["demo"] != "check_failed" {
		t.Fatal("missing source failure", reply)
	}
}

func TestUntrustedScript(t *testing.T) {
	f := newFixture(t, "")
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	for i, bad := range []string{strings.Replace(entry, "1.0.0", "1.1.0", 1), strings.Replace(entry, digest([]byte(demoJS)), strings.Repeat("0", 64), 1), entry} {
		if i == 2 {
			if err := os.WriteFile(filepath.Join(f.trustedDir, "demo.js"), []byte("tampered"), 0600); err != nil {
				t.Fatal(err)
			}
		}
		res := f.post(t, dynamicPath, snapshotRequest(i+1, bad), 200)
		if res["issues"].(map[string]any)["demo"] != "source_untrusted" || len(f.read(t).Dynamic) != 0 {
			t.Fatal(res)
		}
	}
}

// Trusted test TLS CA, public DNS answers and pinned dials to the local fake upstream.
func sourceServer(t *testing.T, h http.HandlerFunc) webPush {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{SerialNumber: big.NewInt(55), DNSNames: []string{"example.com", "other.example.com", "cn.bzmgcn.com", "api.mangadex.org", "komiic.com", "komiic.cc"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewUnstartedServer(h)
	srv.TLS = &tls.Config{Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: key}}}
	srv.StartTLS()
	t.Cleanup(srv.Close)
	w := mockPush("1.1.1.1")
	w.roots = x509.NewCertPool()
	w.roots.AddCert(srv.Certificate())
	w.dial = func(ctx context.Context, network, addr string) (net.Conn, error) {
		if addr != "1.1.1.1:443" && addr != "1.1.1.1:8443" {
			t.Errorf("not pinned: %s", addr)
		}
		return (&net.Dialer{}).DialContext(ctx, network, srv.Listener.Addr().String())
	}
	return w
}

func TestBrokerBoundaries(t *testing.T) {
	hosts := []string{"example.com", "other.example.com"}
	src := &source{Token: "explicit", Cookie: "a=b"}
	w := sourceServer(t, func(rw http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/start":
			if r.Header.Get("Authorization") != "Bearer explicit" || r.Header.Get("Cookie") != "a=b" {
				t.Error("credentials missing")
			}
			http.Redirect(rw, r, "https://other.example.com/end", 302)
		case "/end":
			if r.Header.Get("Authorization") != "" || r.Header.Get("Cookie") != "" {
				t.Error("cross-origin credentials")
			}
			fmt.Fprint(rw, "done")
		case "/bad":
			http.Redirect(rw, r, "https://127.0.0.1/path", 302)
		case "/loop":
			http.Redirect(rw, r, "/loop", 302)
		}
	})
	get := func(w webPush, u string) (responseFrame, error) {
		remaining := int64(checkLimit)
		return w.upstream(t.Context(), requestFrame{URL: u, Method: "GET", Headers: map[string]string{"Authorization": "injected", "Cookie": "bad"}}, hosts, src, &remaining)
	}
	if reply, err := get(w, "https://example.com/start"); err != nil || string(reply.Body) != "done" {
		t.Fatal("redirect", err)
	}
	for _, bad := range []string{"http://example.com", "https://localhost", "https://user@example.com", "https://example.com/bad", "https://example.com/loop", "https://example.com:8080/", "https://other.org", "https://169.254.169.254"} {
		if _, err := get(w, bad); err == nil {
			t.Fatal(bad)
		}
	}
	if _, err := get(mockPush("1.1.1.1", "10.0.0.1"), "https://example.com"); err == nil {
		t.Fatal("mixed DNS")
	}
	var buf bytes.Buffer
	z := gzip.NewWriter(&buf)
	z.Write(make([]byte, responseLimit+1))
	z.Close()
	remaining := int64(checkLimit)
	res := &http.Response{Header: http.Header{"Content-Encoding": []string{"gzip"}}, Body: io.NopCloser(&buf)}
	if _, err := responseBody(res, &remaining); err == nil {
		t.Fatal("gzip overflow")
	}
	for i := 0; i < 5; i++ {
		res = &http.Response{Body: io.NopCloser(bytes.NewReader(make([]byte, responseLimit)))}
		if _, err := responseBody(res, &remaining); (err != nil) != (i == 4) {
			t.Fatal("aggregate", i)
		}
	}
}

func TestSandboxDeadline(t *testing.T) {
	ctx, cancel := context.WithTimeout(t.Context(), 250*time.Millisecond)
	defer cancel()
	in := scriptInput{"demo", "1.0.0", "book", strings.Replace(demoJS, "const result=", "for(;;){}; const result=", 1)}
	start := time.Now()
	if _, code := new(relay).runScript(ctx, in, nil, &source{}); code == 200 || ctx.Err() == nil || time.Since(start) > 3*time.Second {
		t.Fatal("hard stop", code, ctx.Err())
	}
}

func TestRevokeCancelsFetch(t *testing.T) {
	f := newFixture(t, "")
	started := make(chan struct{})
	f.web = sourceServer(t, func(w http.ResponseWriter, r *http.Request) {
		close(started)
		select {
		case <-r.Context().Done():
		case <-time.After(5 * time.Second):
			t.Error("upstream still running")
		}
	})
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	f.post(t, dynamicPath, snapshotRequest(1, entry), 200)
	done := make(chan error, 1)
	go func() { done <- f.poll(t.Context(), 0) }()
	select {
	case <-started:
	case <-time.After(5 * time.Second):
		t.Fatal("missing fetch")
	}
	f.post(t, dynamicPath, snapshotRequest(2, ""), 200)
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("fetch not cancelled")
	}
	if s := f.read(t); len(s.Dynamic) != 0 || len(s.Outbox) != 0 {
		t.Fatal("late write")
	}
}

func TestSandboxSocket(t *testing.T) {
	// Use a short relative path for Darwin's sockaddr_un limit.
	dir, err := os.MkdirTemp(".", "socket-test-")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(dir)
	socket := filepath.Join(dir, "worker.sock")
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	ctx, stop := context.WithCancel(t.Context())
	defer stop()
	cmd := exec.CommandContext(ctx, exe, "--sandbox-server")
	cmd.Env = []string{"RELAY_SANDBOX_SOCKET=" + socket}
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	defer func() { stop(); cmd.Wait() }()
	for deadline := time.Now().Add(4 * time.Second); time.Now().Before(deadline); time.Sleep(10 * time.Millisecond) {
		if _, err := os.Stat(socket); err == nil {
			break
		}
	}
	r := &relay{socket: socket, web: sourceServer(t, func(w http.ResponseWriter, r *http.Request) { fmt.Fprint(w, "<h1>socket</h1>") })}
	in := scriptInput{"demo", "1.0.0", "book", demoJS}
	marker, status := r.runScript(t.Context(), in, []string{"example.com"}, &source{})
	if status != 200 || marker != "socket" {
		t.Fatal("worker IPC", marker, status)
	}
	r.socket += ".missing"
	if _, status = r.runScript(t.Context(), in, []string{"example.com"}, &source{}); status == 200 {
		t.Fatal("local fallback")
	}
}

func TestSandboxBadFramesAndIdentity(t *testing.T) {
	if readFrame(bytes.NewReader([]byte{255, 255, 255, 255}), &requestFrame{}, requestLimit) == nil {
		t.Fatal("oversized frame")
	}
	for _, raw := range []string{
		"class Demo extends ComicSource { key='other';version='1.0.0';comic={loadInfo:async()=>({updateTime:'fake'})}}",
		"class Demo extends ComicSource { key='demo';version='1.0.1';comic={loadInfo:async()=>({updateTime:'fake'})}}",
		"class Demo extends ComicSource { key='demo';version='1.0.0';comic={loadInfo:async()=>({updateTime:require('fs')})}}",
	} {
		if _, status := new(relay).runScript(t.Context(), scriptInput{"demo", "1.0.0", "book", raw}, nil, &source{}); status == 200 {
			t.Fatal("invalid sandbox result")
		}
	}
}

func TestDynamicRestartsAndFreshAuthorization(t *testing.T) {
	f := newFixture(t, "")
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	grant := strings.Replace(entry, "{", `{"token":"explicit","cookie":"sid=value",`, 1)
	f.post(t, dynamicPath, snapshotRequest(1, grant), 200)
	f.change(t, func(s *state) {
		b := s.Dynamic["demo"].Books["book"]
		b.Marker = "old"
		b.Pending = "batch"
		s.Outbox["batch"] = event{}
	})
	old := f.read(t).Dynamic["demo"].Books["book"].Job
	f.post(t, dynamicPath, snapshotRequest(2, entry), 200)
	s := f.read(t)
	src := s.Dynamic["demo"]
	if src.Cookie != "" || src.Token != "" || src.Books["book"].Job == old || src.Books["book"].Marker != "" || len(s.Outbox) > 0 {
		t.Fatal("stale state")
	}
	f.post(t, dynamicPath, snapshotRequest(3, ""), 200)
	reopened, _, err := openStore(f.db.dir, "")
	if err != nil {
		t.Fatal(err)
	}
	f.db = reopened
	f.post(t, dynamicPath, snapshotRequest(2, grant), 409)
	f.post(t, dynamicPath, snapshotRequest(3, ""), 200)
	if len(f.read(t).Dynamic) != 0 {
		t.Fatal("replayed after restart")
	}
}

func TestPollTrustLoss(t *testing.T) {
	testBothTransports(t, func(t *testing.T, f *fixture) {
		entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
		entry = strings.Replace(withTestCredentials(entry), `"book"`, `"book","queued"`, 1)
		req := snapshotRequest(1, entry)
		f.post(t, dynamicPath, req, 200)
		f.change(t, func(s *state) {
			b := s.Dynamic["demo"].Books["queued"]
			b.Pending, b.Due = "event", time.Now().Unix()+interval
			s.Outbox["event"] = event{Retry: b.Due}
		})
		if err := os.WriteFile(filepath.Join(f.trustedDir, "demo.js"), []byte("tampered"), 0600); err != nil {
			t.Fatal(err)
		}
		if err := f.poll(t.Context(), 0); err != nil {
			t.Fatal(err)
		}
		if f.read(t).DynamicRevision != 1 {
			t.Error("trust loss changed revision")
		}
		checkPendingTrust(t, f)
		installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
		f.post(t, dynamicPath, req, 200)
		checkPendingTrust(t, f)
		f.post(t, dynamicPath, snapshotRequest(2, entry), 200)
		if len(f.read(t).Dynamic) != 1 {
			t.Fatal("fresh grant rejected")
		}
	})
}

func TestDynamicLastSync(t *testing.T) {
	f := newFixture(t, "test-123")
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	f.post(t, dynamicPath, snapshotRequest(1, entry), 200)
	if f.post(t, "/v1/status", "{}", 200)["lastSync"] == nil {
		t.Fatal("dynamic-only sync has no lastSync")
	}
}

func TestDynamic401AfterRedirect(t *testing.T) {
	f := newFixture(t, "")
	f.web = sourceServer(t, func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/redirect" {
			http.Redirect(w, r, "https://other.example.com/end", 302)
			return
		}
		w.WriteHeader(401)
	})
	for _, id := range []string{"redirect", "direct"} {
		src := &source{Token: "fixture", Books: map[string]*book{id: {Job: 1}}}
		s := &state{Dynamic: map[string]*source{"demo": src}}
		_, status := f.runScript(t.Context(), scriptInput{"demo", "1.0.0", id, demoJS}, []string{"example.com", "other.example.com"}, src)
		j := s.jobs(1)[0]
		j.record(s, 1, 0, status, "", "")
		if src.Expired != (id == "direct") || src.Books[id].Failure == nil {
			t.Errorf("%s status %d expired %v", id, status, src.Expired)
		}
	}
}

func TestDynamicRateLimitOnReplacement(t *testing.T) {
	f := newFixture(t, "")
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	f.post(t, dynamicPath, snapshotRequest(1, entry), 200)
	f.change(t, func(s *state) { s.jobs(1)[0].record(s, 1, 0, 429, "", "") })
	f.post(t, dynamicPath, snapshotRequest(2, strings.Replace(entry, "book", "new", 1)), 200)
	s := f.read(t)
	if len(s.jobs(interval)) != 0 || len(s.jobs(interval+1)) != 1 {
		t.Fatal("replacement bypassed cooldown")
	}
}

func TestPollTrustResultRequiresCurrentJob(t *testing.T) {
	f := newFixture(t, "test-123")
	entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	f.post(t, dynamicPath, snapshotRequest(1, entry), 200)
	j := f.read(t).jobs(1)[0]
	if err := os.Remove(filepath.Join(f.trustedDir, "manifest.json")); err != nil {
		t.Fatal(err)
	}
	_, status := f.checkDynamic(t.Context(), j)
	installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
	entry = strings.Replace(entry, "{", `{"token":"new",`, 1)
	f.post(t, dynamicPath, snapshotRequest(2, entry), 200)
	s := f.read(t)
	if status != sourceUntrusted || j.record(s, 1, 0, status, "", "") || s.Dynamic["demo"] == nil || len(s.PendingTrust) != 0 {
		t.Fatal("stale rejection affected replacement grant")
	}
	f.socket = filepath.Join(t.TempDir(), "absent")
	if err := f.poll(t.Context(), 0); err != nil {
		t.Fatal(err)
	}
	if src := f.read(t).Dynamic["demo"]; src == nil || src.Books["book"].Failure == nil {
		t.Fatal("sandbox failure must retry without revocation")
	}
}
