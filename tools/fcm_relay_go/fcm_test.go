package main

import (
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

type fcmTransport func(*http.Request) (*http.Response, error)

func (fn fcmTransport) RoundTrip(req *http.Request) (*http.Response, error) { return fn(req) }

func fcmReply(status int, body string) (*http.Response, error) {
	return &http.Response{StatusCode: status, Header: http.Header{"Location": {"https://redirect.invalid/"}}, Body: io.NopCloser(strings.NewReader(body))}, nil
}

func writeFCMFile(t *testing.T, dir, name string, b []byte) {
	t.Helper()
	if err := os.WriteFile(filepath.Join(dir, name), b, 0600); err != nil {
		t.Fatal(err)
	}
}

const (
	fcmConfig  = `{"project":"test-123"}`
	fcmOAuthOK = `{"access_token":"mock-access","expires_in":3600,"token_type":"Bearer"}`
	fcmSendOK  = `{"name":"projects/test-123/messages/1"}`
	fcmTestFID = "abcdefghijklmnopqrstuv"
)

func testFCMSender(t *testing.T) (*fcmSender, string) {
	t.Helper()
	dir := t.TempDir()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	der, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		t.Fatal(err)
	}
	writeFCMFile(t, dir, "project.json", []byte(fcmConfig))
	writeFCMFile(t, dir, "sender.pem", pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der}))
	f, err := loadFCM(dir)
	if err != nil {
		t.Fatal(err)
	}
	return f, dir
}

func TestFCMConfig(t *testing.T) {
	f, dir := testFCMSender(t)
	if f.Project != "test-123" || f.client.Transport.(*http.Transport).Proxy != nil || f.client.Timeout != 8*time.Second {
		t.Fatal("unexpected FCM client configuration")
	}
	writeFCMFile(t, dir, "sender.pem", pem.EncodeToMemory(&pem.Block{Type: "RSA PRIVATE KEY", Bytes: x509.MarshalPKCS1PrivateKey(f.key)}))
	if _, err := loadFCM(dir); err != nil {
		t.Fatal(err)
	}
	for _, raw := range []string{`{}`, `{"Project":"test-123"}`, `{"project":"test-123","project":"other-1"}`, `{"project":"test-123","host":"other"}`, `{"project":"test-123/other"}`, `{"project":"short"}`, fcmConfig + "{}", strings.Repeat(" ", 65536) + fcmConfig} {
		writeFCMFile(t, dir, "project.json", []byte(raw))
		if _, err := loadFCM(dir); err == nil {
			t.Fatal("accepted invalid project")
		}
	}
	writeFCMFile(t, dir, "project.json", []byte(fcmConfig))
	writeFCMFile(t, dir, "sender.pem", []byte("secret"))
	if _, err := loadFCM(dir); err == nil || strings.Contains(err.Error(), dir) {
		t.Fatal("bad key handling")
	}
}

func checkFCMJWT(t *testing.T, key *rsa.PublicKey, jwt string) {
	t.Helper()
	parts := strings.Split(jwt, ".")
	if len(parts) != 3 {
		t.Fatal("invalid JWT")
	}
	decode := func(s string) []byte {
		b, err := base64.RawURLEncoding.DecodeString(s)
		if err != nil {
			t.Fatal(err)
		}
		return b
	}
	digest := sha256.Sum256([]byte(parts[0] + "." + parts[1]))
	if err := rsa.VerifyPKCS1v15(key, crypto.SHA256, digest[:], decode(parts[2])); err != nil {
		t.Fatal(err)
	}
	if string(decode(parts[0])) != `{"alg":"RS256","typ":"JWT"}` {
		t.Fatal("invalid JWT header")
	}
	var claims struct {
		Iss, Scope, Aud string
		Iat, Exp        int64
	}
	if json.Unmarshal(decode(parts[1]), &claims) != nil || claims.Iss != "revenera-sender@test-123.iam.gserviceaccount.com" ||
		claims.Scope != "https://www.googleapis.com/auth/firebase.messaging" || claims.Aud != "https://oauth2.googleapis.com/token" ||
		claims.Exp-claims.Iat != 300 || claims.Iat < time.Now().Unix()-10 || claims.Iat > time.Now().Unix() {
		t.Fatal("invalid JWT claims")
	}
}

func TestFCMSend(t *testing.T) {
	f, _ := testFCMSender(t)
	data := map[string]string{"kind": "follow_v1", "eventId": "abc", "count": "1", "signature": "signed"}
	oauth, sends := 0, 0
	f.client.Transport = fcmTransport(func(r *http.Request) (*http.Response, error) {
		defer r.Body.Close()
		if r.Method != "POST" {
			t.Fatal("unexpected method")
		}
		switch r.URL.String() {
		case "https://oauth2.googleapis.com/token":
			oauth++
			if r.Header.Get("Authorization") != "" || r.Header.Get("Content-Type") != "application/x-www-form-urlencoded" || r.ParseForm() != nil || r.PostForm.Get("grant_type") != "urn:ietf:params:oauth:grant-type:jwt-bearer" {
				t.Fatal("invalid OAuth request")
			}
			checkFCMJWT(t, &f.key.PublicKey, r.PostForm.Get("assertion"))
			return fcmReply(200, fcmOAuthOK)
		case "https://fcm.googleapis.com/v1/projects/test-123/messages:send":
			sends++
			if r.Header.Get("Authorization") != "Bearer mock-access" || r.Header.Get("Content-Type") != "application/json" {
				t.Fatal("invalid FCM headers")
			}
			var got map[string]any
			want := map[string]any{"message": map[string]any{"fid": fcmTestFID, "data": map[string]any{"kind": "follow_v1", "eventId": "abc", "count": "1", "signature": "signed"}, "android": map[string]any{"priority": "HIGH", "ttl": "86400s"}}}
			if json.NewDecoder(r.Body).Decode(&got) != nil || !reflect.DeepEqual(got, want) {
				t.Fatal("incorrect FCM payload")
			}
			return fcmReply(200, fcmSendOK)
		default:
			t.Fatal("unexpected destination")
			return nil, nil
		}
	})
	for i := range 3 {
		if i == 2 {
			f.expires = time.Now().Add(-time.Second)
		}
		if err := f.send(t.Context(), fcmTestFID, data, 86400); err != nil {
			t.Fatal(err)
		}
		if oauth != 1+i/2 || sends != i+1 {
			t.Fatal("incorrect token reuse")
		}
	}
}

func TestFCMRetry(t *testing.T) {
	f, _ := testFCMSender(t)
	for _, last := range []int{200, 401} {
		f.token = ""
		calls := 0
		f.client.Transport = fcmTransport(func(r *http.Request) (*http.Response, error) {
			defer r.Body.Close()
			calls++
			switch calls {
			case 1:
				return fcmReply(200, fcmOAuthOK)
			case 2:
				if r.Header.Get("Authorization") != "Bearer mock-access" {
					t.Fatal("missing token")
				}
				return fcmReply(401, "")
			case 3:
				return fcmReply(200, `{"access_token":"new","expires_in":3600}`)
			case 4:
				if r.Header.Get("Authorization") != "Bearer new" {
					t.Fatal("stale token")
				}
				return fcmReply(last, fcmSendOK)
			default:
				t.Fatal("extra retry")
				return nil, nil
			}
		})
		err := f.send(t.Context(), fcmTestFID, nil, 60)
		if calls != 4 || (err == nil) != (last == 200) || (last == 401 && f.token != "") {
			t.Fatal("incorrect 401 handling")
		}
	}
}

func TestFCMReject(t *testing.T) {
	f, _ := testFCMSender(t)
	for _, tc := range []struct {
		oauth  bool
		status int
		body   string
	}{
		{true, 307, "secret"}, {true, 401, "secret"}, {true, 200, `{"access_token":"bad token","expires_in":300}`},
		{true, 200, `{"access_token":"secret","expires_in":0}`},
		{true, 200, `{"access_token":"secret","expires_in":300,"token_type":null}`},
		{false, 302, "secret"}, {false, 503, "secret"}, {false, 200, `{"name":" "}`},
		{false, 200, `{"name":"ok","error":null}`}, {false, 200, strings.Repeat(" ", 65536) + fcmSendOK},
		{false, 200, "secret"}, {false, 0, "secret"},
	} {
		f.token = ""
		calls := 0
		f.client.Transport = fcmTransport(func(r *http.Request) (*http.Response, error) {
			defer r.Body.Close()
			calls++
			if calls == 1 && !tc.oauth {
				return fcmReply(200, fcmOAuthOK)
			}
			if tc.status == 0 {
				return nil, errors.New("secret")
			}
			return fcmReply(tc.status, tc.body)
		})
		err := f.send(t.Context(), fcmTestFID, nil, 60)
		want := 2
		if tc.oauth {
			want = 1
		}
		if err == nil || calls != want || strings.Contains(err.Error(), "secret") {
			t.Fatalf("unexpected rejection handling for status %d, calls %d", tc.status, calls)
		}
	}
}
