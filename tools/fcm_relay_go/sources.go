package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/aes"
	"crypto/md5"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

type sourceConfig struct {
	API       string `json:"api"`
	Signature string `json:"signature"`
	CopyManga struct {
		Signature string `json:"signature"`
		UMString  string `json:"umstring"`
	} `json:"copy_manga"`
	JM struct {
		Auth    string `json:"auth"`
		Data    string `json:"data"`
		Version string `json:"version"`
	} `json:"jm"`
}

var sourceClient = http.Client{
	Timeout: 10 * time.Second, CheckRedirect: noRedirect,
	Transport: &http.Transport{DisableCompression: true, DisableKeepAlives: true, MaxResponseHeaderBytes: 1 << 16},
}

func sourceGet(ctx context.Context, url string, headers map[string]string) ([]byte, int) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://"+url, nil)
	if err != nil {
		return nil, 0
	}
	limit := int64(1 << 20)
	if req.URL.Host == "picaapi.picacomic.com" {
		limit /= 2
	} else {
		req.Header.Set("User-Agent", "Mozilla/5.0")
		req.Header.Set("Accept-Encoding", "gzip")
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	res, err := sourceClient.Do(req)
	if err != nil {
		return nil, 0
	}
	defer res.Body.Close()
	if res.StatusCode < 100 || res.StatusCode > 599 {
		return nil, 0
	}
	if res.StatusCode != 200 {
		return nil, res.StatusCode
	}
	if res.ContentLength > limit {
		return nil, 0
	}
	raw, err := readLimit(res.Body, limit)
	if err != nil || res.ContentLength >= 0 && int64(len(raw)) != res.ContentLength {
		return nil, 0
	}
	switch strings.ToLower(strings.TrimSpace(strings.Join(res.Header.Values("Content-Encoding"), ","))) {
	case "", "identity":
	case "gzip":
		r := bytes.NewReader(raw)
		z, err := gzip.NewReader(r)
		if err != nil {
			return nil, 0
		}
		defer z.Close()
		z.Multistream(false)
		raw, err = readLimit(z, limit)
		if err != nil || r.Len() != 0 {
			return nil, 0
		}
	default:
		return nil, 0
	}
	if !utf8.Valid(raw) {
		return nil, 0
	}
	return bytes.TrimPrefix(raw, []byte("\xef\xbb\xbf")), 200
}

var sourceZone = time.FixedZone("UTC+8", 8*3600)
var sourceDate = regexp.MustCompile(`^[0-9]{4}-[0-9]{2}-[0-9]{2}([ T][0-9]{2}:[0-9]{2}(:[0-9]{2}(\.[0-9]{1,6})?)?(Z|[+-]([01][0-9]|2[0-3]):[0-5][0-9])?)?$`)

func sourceVersion(s string, requireZone bool) (int64, int) {
	if !sourceDate.MatchString(s) {
		return 0, 0
	}
	layout := time.DateOnly
	if len(s) > 10 {
		s = strings.Replace(s, " ", "T", 1)
		layout += "T15:04"
		if len(s) > 16 && s[16] == ':' {
			layout += ":05"
		}
	}
	if requireZone || strings.ContainsAny(s[10:], "Z+-") {
		layout += "Z07:00"
	}
	t, err := time.ParseInLocation(layout, s, sourceZone)
	if err != nil || t.Year() < 2000 || t.After(time.Now().Add(24*time.Hour)) {
		return 0, 0
	}
	return t.UnixMilli(), 200
}

func (cfg sourceConfig) fetch(ctx context.Context, source, id, token string) (int64, int) {
	if !validEntry(source, []string{id}, token) {
		return 0, 0
	}
	switch source {
	case "picacg":
		return cfg.pica(ctx, id, token)
	case "copy_manga":
		raw, status := sourceGet(ctx, "www.copy20.com/comic/"+id, nil)
		if status == 200 {
			date, fallback := copyPublic(string(raw), id)
			if !fallback {
				return sourceVersion(date, false)
			}
		} else if status != 401 || token == "" {
			return 0, status
		}
		if token != "" {
			return cfg.copyDetail(ctx, id, token)
		}
	case "jm":
		return cfg.album(ctx, id)
	case "baihehui", "ehentai":
		url := "www.yamibo.com/manga/" + id
		if source == "ehentai" {
			url = "e-hentai.org/g/" + id + "/"
		}
		raw, status := sourceGet(ctx, url, nil)
		if status != 200 {
			return 0, status
		}
		return htmlRevision(string(raw), source, id)
	}
	return 0, 0
}

func (cfg sourceConfig) pica(ctx context.Context, id, token string) (int64, int) {
	if cfg.API == "" || cfg.Signature == "" {
		return 0, 0
	}
	path := "comics/" + id
	stamp := strconv.FormatInt(time.Now().Round(time.Second).Unix(), 10)
	uuid := []byte(randomHex(16))
	uuid[12] = '4'
	uuid[16] = "89ab"[strings.IndexByte("0123456789abcdef", uuid[16])&3]
	nonce := string(uuid)
	material := strings.ToLower(path + stamp + nonce + "GET" + cfg.API)
	raw, status := sourceGet(ctx, "picaapi.picacomic.com/"+path, map[string]string{
		"api-key": cfg.API, "accept": "application/vnd.picacomic.com.v1+json", "app-channel": "3", "authorization": token, "time": stamp, "nonce": nonce,
		"app-version": "2.2.1.3.3.4", "app-uuid": "defaultUuid", "image-quality": "original", "app-platform": "android", "app-build-version": "45", "user-agent": "okhttp/3.8.1",
		"Content-Type": "application/json; charset=UTF-8", "version": "v1.5.4", "signature": hex.EncodeToString(mac([]byte(cfg.Signature), []byte(material))), "http_client": "dart:io",
	})
	if status != 200 {
		return 0, status
	}
	var body struct {
		Data struct {
			Comic struct {
				ID      string `json:"_id"`
				Updated string `json:"updated_at"`
			}
		}
	}
	if json.Unmarshal(raw, &body) != nil || body.Data.Comic.ID != id {
		return 0, 0
	}
	return sourceVersion(body.Data.Comic.Updated, true)
}

var copyUM = regexp.MustCompile(`^[ -~]+$`)

func (cfg sourceConfig) copyDetail(ctx context.Context, id, token string) (int64, int) {
	c := cfg.CopyManga
	key, err := base64.StdEncoding.DecodeString(c.Signature)
	if err != nil || len(key) == 0 || strings.ContainsAny(c.Signature, "\r\n") || len(c.UMString) > 4096 || !copyUM.MatchString(c.UMString) {
		return 0, 0
	}
	host, err := os.Hostname()
	if err != nil {
		return 0, 0
	}
	seed := mac(key, []byte("relay-device:"+host))
	device := []byte("AA0A.000000.000")
	for i, pos := range []int{0, 1, 3} {
		device[pos] = 'A' + seed[i]%26
	}
	for i, pos := range []int{2, 5, 6, 7, 8, 9, 10, 12, 13, 14} {
		device[pos] = '0' + seed[3+i]%10
	}
	now := time.Now().In(sourceZone)
	stamp := strconv.FormatInt(now.Unix(), 10)
	raw, status := sourceGet(ctx, "api.copy2000.online/api/v3/comic2/"+id+"?in_mainland=false&platform=3", map[string]string{
		"User-Agent": "COPY/3.0.9", "source": "copyApp", "platform": "3", "referer": "com.copymanga.app-3.0.9", "version": "3.0.9", "region": "0",
		"dt": now.Format("2006.01.02"), "device": string(device), "pseudoid": hex.EncodeToString(seed[len(seed)-8:]), "Accept": "application/json",
		"authorization": "Token " + token, "umstring": c.UMString, "x-auth-timestamp": stamp, "x-auth-signature": hex.EncodeToString(mac(key, []byte(stamp))),
	})
	if status != 200 {
		return 0, status
	}
	var body struct {
		Code    json.RawMessage
		Results struct {
			Comic struct {
				Path    string `json:"path_word"`
				Updated string `json:"datetime_updated"`
			}
		}
	}
	if json.Unmarshal(raw, &body) != nil {
		return 0, 0
	}
	if body.Code != nil {
		var code int
		if json.Unmarshal(body.Code, &code) != nil || code < 100 || code > 599 {
			return 0, 0
		}
		if code != 200 {
			return 0, code
		}
	}
	if body.Results.Comic.Path != id {
		return 0, 0
	}
	return sourceVersion(body.Results.Comic.Updated, false)
}

func (cfg sourceConfig) album(ctx context.Context, id string) (int64, int) {
	j := cfg.JM
	if j.Auth == "" || j.Data == "" || j.Version == "" {
		return 0, 0
	}
	stamp := strconv.FormatInt(time.Now().Unix(), 10)
	// JM's guest protocol uses the hex digest text as the AES-256 key.
	digest := func(s string) string { sum := md5.Sum([]byte(stamp + s)); return hex.EncodeToString(sum[:]) }
	raw, status := sourceGet(ctx, "www.cdnhjk.net/album?id="+id, map[string]string{
		"Accept": "*/*", "Origin": "https://localhost", "Referer": "https://localhost/", "X-Requested-With": "com.example.app",
		"token": digest(j.Auth), "tokenparam": stamp + "," + j.Version,
	})
	if status != 200 {
		return 0, status
	}
	var envelope struct{ Data string }
	if json.Unmarshal(raw, &envelope) != nil || strings.ContainsAny(envelope.Data, "\r\n") {
		return 0, 0
	}
	data, err := base64.StdEncoding.DecodeString(envelope.Data)
	if err != nil || len(data) == 0 || len(data)%aes.BlockSize != 0 {
		return 0, 0
	}
	block, _ := aes.NewCipher([]byte(digest(j.Data)))
	for off := 0; off < len(data); off += aes.BlockSize {
		block.Decrypt(data[off:], data[off:])
	}
	pad := int(data[len(data)-1])
	if pad < 1 || pad > aes.BlockSize || !bytes.Equal(data[len(data)-pad:], bytes.Repeat([]byte{byte(pad)}, pad)) {
		return 0, 0
	}
	return albumRevision(data[:len(data)-pad], id)
}

func albumRevision(raw []byte, id string) (int64, int) {
	var album struct {
		ID     json.Number
		Series []struct{ ID json.Number }
		Pages  json.Number `json:"total_photos"`
	}
	if !utf8.Valid(raw) || json.Unmarshal(raw, &album) != nil || album.ID.String() != id || album.Series == nil {
		return 0, 0
	}
	latest, _ := album.ID.Int64()
	for _, chapter := range album.Series {
		if !validEntry("jm", []string{chapter.ID.String()}, "") {
			return 0, 0
		}
		n, _ := chapter.ID.Int64()
		latest = max(latest, n)
	}
	pages, err := album.Pages.Int64()
	if err != nil || pages < 1 || pages > 999999 {
		return 0, 0
	}
	return latest*1000000 + pages, 200
}
