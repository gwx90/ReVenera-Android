package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"math/big"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func validAuthorization(header, public, aud string) bool {
	token, k, ok := strings.Cut(strings.TrimPrefix(header, "vapid t="), ", k=")
	parts := strings.Split(token, ".")
	if !ok || !strings.HasPrefix(header, "vapid t=") || k != public || len(k) != 87 || len(parts) != 3 {
		return false
	}
	decode := base64.RawURLEncoding.Strict().DecodeString
	b, err := decode(k)
	if err != nil || len(b) != 65 || b[0] != 4 {
		return false
	}
	x, y := new(big.Int).SetBytes(b[1:33]), new(big.Int).SetBytes(b[33:])
	if !elliptic.P256().IsOnCurve(x, y) {
		return false
	}
	key := &ecdsa.PublicKey{Curve: elliptic.P256(), X: x, Y: y}
	meta, err := decode(parts[0])
	var h struct{ Alg, Typ string }
	if err != nil || json.Unmarshal(meta, &h) != nil || h.Alg != "ES256" || h.Typ != "JWT" {
		return false
	}
	body, err := decode(parts[1])
	var c struct {
		Aud, Sub string
		Exp      int64
	}
	if err != nil || json.Unmarshal(body, &c) != nil || c.Aud != aud {
		return false
	}
	contact, err := url.Parse(c.Sub)
	left := c.Exp - time.Now().Unix()
	if err != nil || contact.Scheme != "https" || contact.Host == "" || left < 595 || left > 600 {
		return false
	}
	signature, err := decode(parts[2])
	hash := sha256.Sum256([]byte(parts[0] + "." + parts[1]))
	return err == nil && len(signature) == 64 && ecdsa.Verify(key, hash[:], new(big.Int).SetBytes(signature[:32]), new(big.Int).SetBytes(signature[32:]))
}

func TestVAPIDPersistsAcrossRestartAndUnpair(t *testing.T) {
	f := newFixture(t, "")
	public := f.post(t, "/v2/pair", f.issue(t), 200)["vapid"].(string)
	path := filepath.Join(f.db.dir, "vapid.der")
	if info, err := os.Stat(path); err != nil || info.Mode().Perm() != 0600 {
		t.Fatal("VAPID permissions")
	}
	if f.db.vapid.Equal(f.cert.PrivateKey) {
		t.Fatal("TLS key reused")
	}
	t.Setenv("RELAY_DATA", f.db.dir)
	if err := run(t.Context(), []string{"unpair"}); err != nil {
		t.Fatal(err)
	}
	db, _, err := openStore(f.db.dir, "")
	if err != nil || !db.vapid.Equal(f.db.vapid) || f.read(t).VAPID != public {
		t.Fatal("signing key changed")
	}
	for raw, want := range map[string]string{
		"https://PUSH.Example.com:443/topic?id=123": "https://push.example.com",
		"https://push.example.com:8443/a":           "https://push.example.com:8443",
		"https://[2606:4700:4700::1111]/topic":      "https://[2606:4700:4700::1111]",
	} {
		u, err := pushURL(raw)
		if err != nil {
			t.Fatal(err)
		}
		auth, err := vapidAuthorization(db.vapid, u, time.Now())
		if err != nil || !validAuthorization(auth, public, want) {
			t.Fatal("wrong origin or invalid ES256 signature")
		}
	}
	if err := os.Remove(path); err != nil {
		t.Fatal(err)
	}
	if _, _, err := openStore(f.db.dir, ""); err == nil {
		t.Fatal("silently replaced missing key")
	}
	f.change(t, func(s *state) { s.VAPID = "" })
	if _, _, err := openStore(f.db.dir, ""); err != nil || len(f.read(t).VAPID) != 87 {
		t.Fatal("legacy upgrade failed")
	}
	private := newFixture(t, "test-123")
	if _, err := os.Stat(filepath.Join(private.db.dir, "vapid.der")); !os.IsNotExist(err) {
		t.Fatal("FCM mode created VAPID")
	}
}
