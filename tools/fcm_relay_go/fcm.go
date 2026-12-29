package main

import (
	"bytes"
	"context"
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const fcmOAuthURL = "https://oauth2.googleapis.com/token"

var (
	fcmProjectPattern = regexp.MustCompile(`^[a-z][a-z0-9-]{4,28}[a-z0-9]$`)
	fcmTokenPattern   = regexp.MustCompile(`^[A-Za-z0-9._~+/-]+=*$`)
)

type fcmSender struct {
	Project string
	key     *rsa.PrivateKey
	client  *http.Client

	mu      sync.Mutex
	token   string
	expires time.Time
}

func loadFCM(dir string) (*fcmSender, error) {
	invalid := errors.New("invalid FCM configuration")
	raw, err := readConfig(dir, "project.json")
	config := parseObject(raw)
	project, _ := config.text("project")
	if err != nil || len(config) != 1 || !fcmProjectPattern.MatchString(project) {
		return nil, invalid
	}
	raw, err = readConfig(dir, "sender.pem")
	if err != nil {
		return nil, invalid
	}
	block, rest := pem.Decode(raw)
	if block == nil || len(bytes.TrimSpace(rest)) != 0 || len(block.Headers) != 0 {
		return nil, invalid
	}
	var private *rsa.PrivateKey
	switch block.Type {
	case "PRIVATE KEY":
		parsed, e := x509.ParsePKCS8PrivateKey(block.Bytes)
		if e == nil {
			private, _ = parsed.(*rsa.PrivateKey)
		}
	case "RSA PRIVATE KEY":
		private, _ = x509.ParsePKCS1PrivateKey(block.Bytes)
	}
	if private == nil || private.Validate() != nil {
		return nil, invalid
	}
	return &fcmSender{Project: project, key: private, client: &http.Client{
		Transport: &http.Transport{MaxResponseHeaderBytes: 64 << 10, IdleConnTimeout: 90 * time.Second},
		Timeout:   8 * time.Second, CheckRedirect: noRedirect,
	}}, nil
}

func (f *fcmSender) assertion(now int64) (string, error) {
	claims, _ := json.Marshal(map[string]any{
		"iss":   "revenera-sender@" + f.Project + ".iam.gserviceaccount.com",
		"scope": "https://www.googleapis.com/auth/firebase.messaging",
		"aud":   fcmOAuthURL, "iat": now, "exp": now + 300,
	})
	encode := base64.RawURLEncoding.EncodeToString
	unsigned := encode([]byte(`{"alg":"RS256","typ":"JWT"}`)) + "." + encode(claims)
	digest := sha256.Sum256([]byte(unsigned))
	sig, err := rsa.SignPKCS1v15(rand.Reader, f.key, crypto.SHA256, digest[:])
	if err != nil {
		return "", errors.New("FCM signing failed")
	}
	return unsigned + "." + encode(sig), nil
}

func (f *fcmSender) post(ctx context.Context, endpoint, contentType, token string, body []byte) (int, map[string]json.RawMessage, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(body))
	if err != nil {
		return 0, nil, errors.New("invalid FCM request")
	}
	req.Header.Set("Content-Type", contentType)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := f.client.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return 0, nil, ctx.Err()
		}
		return 0, nil, errors.New("FCM transport failed")
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return resp.StatusCode, nil, errors.New("FCM upstream rejected request")
	}
	raw, err := readLimit(resp.Body, 64<<10)
	var result map[string]json.RawMessage
	if err != nil || json.Unmarshal(raw, &result) != nil || result == nil || result["error"] != nil {
		return 0, nil, errors.New("invalid FCM upstream response")
	}
	return resp.StatusCode, result, nil
}

func (f *fcmSender) access(ctx context.Context) (string, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return "", err
	}
	start := time.Now()
	if f.token != "" && start.Before(f.expires) {
		return f.token, nil
	}
	assertion, err := f.assertion(start.Unix())
	if err != nil {
		return "", err
	}
	form := url.Values{"grant_type": {"urn:ietf:params:oauth:grant-type:jwt-bearer"}, "assertion": {assertion}}
	_, result, err := f.post(ctx, fcmOAuthURL, "application/x-www-form-urlencoded", "", []byte(form.Encode()))
	if err != nil {
		return "", err
	}
	var token, kind string
	var lifetime int64
	if json.Unmarshal(result["access_token"], &token) != nil || !fcmTokenPattern.MatchString(token) ||
		json.Unmarshal(result["expires_in"], &lifetime) != nil || lifetime <= 0 ||
		(result["token_type"] != nil && (json.Unmarshal(result["token_type"], &kind) != nil || kind != "Bearer")) {
		return "", errors.New("invalid OAuth response")
	}
	f.token = token
	f.expires = start.Add(time.Duration(min(lifetime, 3600)-60) * time.Second)
	return token, nil
}

func (f *fcmSender) send(ctx context.Context, fid string, data map[string]string, ttl int) error {
	body, _ := json.Marshal(map[string]any{"message": map[string]any{
		"fid": fid, "data": data, "android": map[string]string{"priority": "HIGH", "ttl": strconv.Itoa(ttl) + "s"},
	}})
	endpoint := "https://fcm.googleapis.com/v1/projects/" + f.Project + "/messages:send"
	for range 2 {
		token, err := f.access(ctx)
		if err != nil {
			return err
		}
		status, result, err := f.post(ctx, endpoint, "application/json", token, body)
		if status == http.StatusUnauthorized {
			f.mu.Lock()
			if f.token == token {
				f.token = ""
			}
			f.mu.Unlock()
			continue
		}
		if err != nil {
			return err
		}
		var name string
		if json.Unmarshal(result["name"], &name) != nil || strings.TrimSpace(name) == "" {
			return errors.New("invalid FCM response")
		}
		return nil
	}
	return errors.New("FCM authorization rejected")
}
