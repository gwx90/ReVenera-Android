package main

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/ecdsa"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"time"
)

type pushTarget struct {
	url  *url.URL
	ips  []netip.Addr
	key  *ecdh.PublicKey
	auth []byte
}

func pushKey(s string, n int) ([]byte, error) {
	enc := base64.RawURLEncoding
	if strings.HasSuffix(s, "=") {
		enc = base64.URLEncoding
	}
	if len(s) != enc.EncodedLen(n) {
		return nil, errPushEndpoint
	}
	b, err := enc.Strict().DecodeString(s)
	if err != nil || len(b) != n {
		return nil, errPushEndpoint
	}
	return b, nil
}

func (w webPush) target(ctx context.Context, ep endpoint) (pushTarget, error) {
	var t pushTarget
	u, err := pushURL(ep.URL)
	if err != nil {
		return t, err
	}
	t.url = u
	if ep.P256dh != "" || ep.Auth != "" {
		pub, err := pushKey(ep.P256dh, 65)
		if err != nil {
			return t, err
		}
		t.key, err = ecdh.P256().NewPublicKey(pub)
		if err != nil {
			return t, errPushEndpoint
		}
		t.auth, err = pushKey(ep.Auth, 16)
		if err != nil {
			return t, err
		}
	}
	t.ips, err = w.resolve(ctx, u.Hostname())
	if err != nil {
		return t, err
	}
	if t.key == nil && (w.PlainHost == "" || u.Host != w.PlainHost) {
		return t, errUnsupported
	}
	return t, nil
}

func (w webPush) validate(ctx context.Context, ep endpoint) error {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	_, err := w.target(ctx, ep)
	return err
}

// RFC 8291 sections 3-4: one final aes128gcm record with a fresh sender key.
func (t pushTarget) encrypt(body []byte) ([]byte, error) {
	sender, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return nil, err
	}
	shared, err := sender.ECDH(t.key)
	if err != nil {
		return nil, err
	}
	pub := sender.PublicKey().Bytes()
	info := "WebPush: info\x00" + string(t.key.Bytes()) + string(pub)
	ikm, err := hkdf.Key(sha256.New, shared, t.auth, info, 32)
	if err != nil {
		return nil, err
	}
	salt := make([]byte, 16)
	rand.Read(salt)
	key, err := hkdf.Key(sha256.New, ikm, salt, "Content-Encoding: aes128gcm\x00", 16)
	if err != nil {
		return nil, err
	}
	nonce, err := hkdf.Key(sha256.New, ikm, salt, "Content-Encoding: nonce\x00", 12)
	if err != nil {
		return nil, err
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	header := binary.BigEndian.AppendUint32(salt, 4096)
	header = append(append(header, byte(len(pub))), pub...)
	return gcm.Seal(header, nonce, append(bytes.Clone(body), 2), nil), nil
}

var errPushDelivery = errors.New("push delivery failed")

func (w webPush) send(ctx context.Context, ep endpoint, body []byte, ttl int, key *ecdsa.PrivateKey) error {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if ttl < 0 || len(body) > 4096 {
		return errPushDelivery
	}
	t, err := w.target(ctx, ep)
	if err != nil {
		return err
	}
	if t.key != nil {
		// The 4096-byte limit includes the 86-byte header, delimiter and 16-byte tag.
		if len(body) > 3993 {
			return errPushDelivery
		}
		body, err = t.encrypt(body)
		if err != nil {
			return err
		}
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, ep.URL, bytes.NewReader(body))
	if err != nil {
		return errPushEndpoint
	}
	auth, err := vapidAuthorization(key, t.url, time.Now())
	if err != nil {
		return errPushDelivery
	}
	req.Header.Set("Authorization", auth)
	req.Header.Set("TTL", strconv.Itoa(ttl))
	req.Header.Set("Content-Type", "application/octet-stream")
	if t.key != nil {
		req.Header.Set("Content-Encoding", "aes128gcm")
	}
	client := w.pinnedClient(t)
	// Do not expose subscription URLs through transport errors.
	res, err := client.Do(req)
	if err != nil {
		return errPushDelivery
	}
	defer res.Body.Close()
	if res.StatusCode/100 != 2 {
		return errPushDelivery
	}
	if _, err := readLimit(res.Body, 16<<10); err != nil {
		return errPushDelivery
	}
	return nil
}

func (w webPush) pinnedClient(t pushTarget) *http.Client {
	port := t.url.Port()
	if port == "" {
		port = "443"
	}
	dial := w.dial
	if dial == nil {
		dial = (&net.Dialer{Timeout: 3 * time.Second}).DialContext
	}
	// A fresh transport prevents proxy use, connection reuse and a second DNS lookup.
	tr := &http.Transport{
		DisableKeepAlives: true, DisableCompression: true, MaxResponseHeaderBytes: 16 << 10,
		TLSClientConfig: &tls.Config{ServerName: t.url.Hostname(), RootCAs: w.roots, MinVersion: tls.VersionTLS12},
		DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
			for _, ip := range t.ips {
				conn, err := dial(ctx, network, net.JoinHostPort(ip.String(), port))
				if err == nil {
					return conn, nil
				}
				if ctx.Err() != nil {
					break
				}
			}
			return nil, errPushDelivery
		},
	}
	return &http.Client{Transport: tr, CheckRedirect: noRedirect}
}
