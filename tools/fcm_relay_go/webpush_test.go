package main

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/rand"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"sync/atomic"
	"testing"
)

func mockPush(ips ...string) webPush {
	return webPush{PlainHost: "example.com:8443", lookup: func(context.Context, string, string) ([]netip.Addr, error) {
		var out []netip.Addr
		for _, ip := range ips {
			out = append(out, netip.MustParseAddr(ip))
		}
		return out, nil
	}}
}

func TestWebPushValidation(t *testing.T) {
	ctx := t.Context()
	w := mockPush("1.1.1.1", "2606:4700:4700::1111")
	ep := endpoint{URL: "https://example.com:8443/token"}
	if err := w.validate(ctx, ep); err != nil {
		t.Fatal(err)
	}
	for _, host := range []string{"", "*", "example.com", "example.com:443", "EXAMPLE.com:8443"} {
		other := w
		other.PlainHost = host
		if err := other.validate(ctx, ep); err != errUnsupported {
			t.Errorf("%q: %v", host, err)
		}
	}
	for _, raw := range []string{"http://example.com", "https://@example.com", "https://a:b@example.com", "https://example.com/x%20", "https://example.com/?x=%00", "https://example.com/#", "https://example.com\\x", "https://example.com/" + strings.Repeat("a", 4096)} {
		if _, err := pushURL(raw); err == nil {
			t.Errorf("accepted %.64s", raw)
		}
	}
	for _, host := range []string{"example.com:", "example.com:0", "example.com:65536", "example.com.", "example.123", "example.0xff", "[example.com]", "a..com", "-a.com", "127.1", "0x7f000001", "0177.0.0.1", "2130706433", "[::ffff:1.1.1.1]", "[::1]", "[fe80::1%25eth0]", "10.0.0.1", "169.254.169.254"} {
		if _, err := pushURL("https://" + host); err == nil {
			t.Errorf("accepted %s", host)
		}
	}
	for _, ip := range strings.Fields("0.0.0.1 127.0.0.1 100.64.1.1 100.100.100.200 168.63.129.16 169.254.169.254 fd00:ec2::254 172.16.1.1 192.168.1.1 192.0.0.1 192.0.2.1 192.88.99.1 198.18.1.1 198.51.100.1 203.0.113.1 224.0.0.1 240.0.0.1 :: ::ffff:1.1.1.1 fc00::1 fe80::1 ff02::1 64:ff9b::1 2001:1::1 2001:db8::1 2002::1 3fff::1") {
		if err := mockPush("1.1.1.1", ip).validate(ctx, ep); err != errPushEndpoint {
			t.Errorf("mixed %s: %v", ip, err)
		}
	}
	if err := mockPush().validate(ctx, ep); err != errPushEndpoint {
		t.Fatal("empty DNS")
	}
	for _, bad := range []endpoint{{ep.URL, "a", ""}, {ep.URL, "", "b"}, {ep.URL, base64.RawURLEncoding.EncodeToString(make([]byte, 65)), base64.RawURLEncoding.EncodeToString(make([]byte, 16))}} {
		if err := w.validate(ctx, bad); err != errPushEndpoint {
			t.Error("invalid keys allowed")
		}
	}
}

func TestWebPushRebinding(t *testing.T) {
	key := newFixture(t, "").db.vapid
	ep := endpoint{URL: "https://example.com:8443/token"}
	w := mockPush("1.1.1.1")
	if err := w.validate(t.Context(), ep); err != nil {
		t.Fatal(err)
	}
	w.lookup = mockPush("127.0.0.1").lookup
	w.dial = func(context.Context, string, string) (net.Conn, error) {
		t.Error("dialed after rebind")
		return nil, errPushDelivery
	}
	if err := w.send(t.Context(), ep, nil, 1, key); err != errPushEndpoint {
		t.Fatal(err)
	}
}

func pushServer(t *testing.T, h http.HandlerFunc) webPush {
	s := httptest.NewTLSServer(h)
	t.Cleanup(s.Close)
	w := mockPush("1.1.1.1")
	w.roots = x509.NewCertPool()
	w.roots.AddCert(s.Certificate())
	w.dial = func(ctx context.Context, network, addr string) (net.Conn, error) {
		if addr != "1.1.1.1:8443" {
			t.Errorf("unpinned dial %q", addr)
		}
		return (&net.Dialer{}).DialContext(ctx, network, s.Listener.Addr().String())
	}
	return w
}

func TestWebPushRedirectAndTLS(t *testing.T) {
	key := newFixture(t, "").db.vapid
	var calls atomic.Int32
	w := pushServer(t, func(rw http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		b, _ := io.ReadAll(r.Body)
		if string(b) != "test" || r.Header.Get("Content-Encoding") != "" {
			t.Error("bad plaintext")
		}
		http.Redirect(rw, r, "/other", 302)
	})
	ep := endpoint{URL: "https://example.com:8443/token"}
	if w.send(t.Context(), ep, []byte("test"), 0, key) == nil || calls.Load() != 1 {
		t.Fatal("redirect accepted or followed")
	}
	w.PlainHost = "wrong.example:8443"
	ep.URL = "https://" + w.PlainHost + "/token"
	if w.send(t.Context(), ep, nil, 0, key) == nil || calls.Load() != 1 {
		t.Fatal("hostname mismatch accepted")
	}
}

func TestWebPushRoundTrip(t *testing.T) {
	key := newFixture(t, "").db.vapid
	receiver, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	auth := make([]byte, 16)
	rand.Read(auth)
	ua := receiver.PublicKey().Bytes()
	ep := endpoint{"https://example.com:8443/token", base64.RawURLEncoding.EncodeToString(ua), base64.URLEncoding.EncodeToString(auth)}
	wire := make(chan []byte, 1)
	w := pushServer(t, func(rw http.ResponseWriter, r *http.Request) {
		if r.Method != "POST" || r.URL.Path != "/token" || r.Host != "example.com:8443" || r.TLS.ServerName != "example.com" || r.Header.Get("TTL") != "42" || r.Header.Get("Content-Encoding") != "aes128gcm" || r.Header.Get("Content-Type") != "application/octet-stream" {
			t.Error("bad POST")
		}
		b, _ := io.ReadAll(r.Body)
		wire <- b
		rw.WriteHeader(201)
	})
	w.PlainHost = ""
	if err := w.validate(t.Context(), ep); err != nil {
		t.Fatal(err)
	}
	if w.send(t.Context(), ep, make([]byte, 3994), 42, key) == nil {
		t.Fatal("oversized message")
	}
	body := bytes.Repeat([]byte("a"), 3993)
	if err := w.send(t.Context(), ep, body, 42, key); err != nil {
		t.Fatal(err)
	}
	b := <-wire
	if len(b) != 4096 || binary.BigEndian.Uint32(b[16:20]) != 4096 || b[20] != 65 {
		t.Fatal("record header")
	}
	pub, err := ecdh.P256().NewPublicKey(b[21:86])
	if err != nil {
		t.Fatal(err)
	}
	shared, err := receiver.ECDH(pub)
	if err != nil {
		t.Fatal(err)
	}
	// Independent single-block HKDF using the receiver side of RFC 8291.
	info := append(append([]byte("WebPush: info\x00"), ua...), pub.Bytes()...)
	ikm := mac(mac(auth, shared), append(info, 1))
	prk := mac(b[:16], ikm)
	block, err := aes.NewCipher(mac(prk, []byte("Content-Encoding: aes128gcm\x00\x01"))[:16])
	if err != nil {
		t.Fatal(err)
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		t.Fatal(err)
	}
	plain, err := gcm.Open(nil, mac(prk, []byte("Content-Encoding: nonce\x00\x01"))[:12], b[86:], nil)
	if err != nil || !bytes.Equal(plain, append(body, 2)) {
		t.Fatalf("decrypt: %v", err)
	}
}

func TestWebPushLimits(t *testing.T) {
	key := newFixture(t, "").db.vapid
	var calls atomic.Int32
	w := pushServer(t, func(rw http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		rw.Write(make([]byte, (16<<10)+1))
	})
	ep := endpoint{URL: "https://example.com:8443/token"}
	if w.send(t.Context(), ep, nil, -1, key) == nil || w.send(t.Context(), ep, make([]byte, 4097), 1, key) == nil || calls.Load() != 0 {
		t.Fatal("invalid request reached server")
	}
	if w.send(t.Context(), ep, nil, 1, key) == nil || calls.Load() != 1 {
		t.Fatal("oversized response")
	}
}

func TestEncryptedPreview(t *testing.T) {
	f := newFixture(t, "")
	public := f.post(t, "/v2/pair", f.issue(t), 200)["vapid"].(string)
	f.web = pushServer(t, func(w http.ResponseWriter, req *http.Request) {
		if !validAuthorization(req.Header.Get("Authorization"), public, "https://example.com:8443") {
			t.Error("preview VAPID did not match pairing")
		}
		if req.Header.Get("Content-Encoding") != "aes128gcm" || req.Header.Get("TTL") != "60" || req.ContentLength <= 103 {
			t.Error("missing encrypted preview")
		}
		w.WriteHeader(201)
	})
	f.web.PlainHost = ""
	f.post(t, "/v2/sync", syncEmpty, 200)
	receiver, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	auth := make([]byte, 16)
	rand.Read(auth)
	b64 := base64.RawURLEncoding.EncodeToString
	body := strings.TrimSuffix(upBody, "}") + `,"p256dh":"` + b64(receiver.PublicKey().Bytes()) + `","auth":"` + b64(auth) + `"}`
	f.post(t, "/v2/push-endpoint", body, 200)
	f.post(t, "/v1/test", "{}", 202)
	f.post(t, "/v2/push-endpoint", strings.Replace(body, b64(auth), "bad", 1), 400)
	if f.read(t).Endpoint.Auth != b64(auth) {
		t.Fatal("invalid keys replaced working endpoint")
	}
}

func TestUnpairDuringEndpointValidation(t *testing.T) {
	f := newFixture(t, "")
	f.post(t, "/v2/sync", syncEmpty, 200)
	f.web.lookup = func(context.Context, string, string) ([]netip.Addr, error) {
		f.change(t, (*state).unpair)
		return []netip.Addr{netip.MustParseAddr("1.1.1.1")}, nil
	}
	f.post(t, "/v2/push-endpoint", upBody, 403)
	s := f.read(t)
	if s.Secret == f.secret || s.Endpoint.URL != "" || s.Registration != "" {
		t.Fatal("old registration survived unpair")
	}
}
