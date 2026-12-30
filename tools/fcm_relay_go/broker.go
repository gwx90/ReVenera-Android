package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"io"
	"net/http"
	"net/url"
	"slices"
	"strings"
)

const (
	responseLimit = 4 << 20
	checkLimit    = 16 << 20
	maxRequests   = 32
)

type requestFrame struct {
	URL, Method, Body string
	Headers           map[string]string
	Marker            string
}
type responseFrame struct {
	authorized bool // Parent only. Cross-origin responses cannot expire the session.
	Status     int
	Body       []byte
}

// Only the parent sees credentials. Even an allowed secondary origin cannot
// request a copy. A cross-origin hop permanently drops them for that chain.
func (w webPush) upstream(ctx context.Context, q requestFrame, hosts []string, src *source, remaining *int64) (responseFrame, error) {
	if len(hosts) == 0 || (q.Method != "GET" && q.Method != "POST") || len(q.Body) > 128<<10 || q.Method == "GET" && q.Body != "" {
		return responseFrame{}, errInvalid
	}
	u, err := url.Parse(q.URL)
	if err != nil {
		return responseFrame{}, errInvalid
	}
	authorized := true
	for hop := 0; hop <= 3; hop++ {
		if u.Scheme != "https" || u.User != nil || u.Fragment != "" || u.Opaque != "" || len(u.String()) > 4096 ||
			!slices.Contains(hosts, u.Host) || u.Hostname() != u.Host {
			return responseFrame{}, errInvalid
		}
		// Validate the full authority as in WebPush. Percent escapes are allowed
		// only in the path/query of the source URL, never in its authority.
		if _, err := pushURL("https://" + u.Host); err != nil {
			return responseFrame{}, errInvalid
		}
		ips, err := w.resolve(ctx, u.Hostname())
		if err != nil {
			return responseFrame{}, err
		}
		req, err := http.NewRequestWithContext(ctx, q.Method, u.String(), bytes.NewBufferString(q.Body))
		if err != nil {
			return responseFrame{}, err
		}
		for key, value := range q.Headers {
			switch http.CanonicalHeaderKey(key) {
			case "Accept", "Content-Type", "User-Agent", "Referer", "Accept-Language":
				if len(value) > 4096 || !headerValue.MatchString(value) {
					return responseFrame{}, errInvalid
				}
				req.Header.Set(key, value)
			}
		}
		authorized = authorized && u.Host == hosts[0]
		if authorized {
			if src.Token != "" {
				req.Header.Set("Authorization", "Bearer "+src.Token)
			}
			if src.Cookie != "" {
				req.Header.Set("Cookie", src.Cookie)
			}
		}
		req.Header.Set("Accept-Encoding", "gzip")
		res, err := w.pinnedClient(pushTarget{url: u, ips: ips}).Do(req)
		if err != nil {
			return responseFrame{}, err
		}
		switch res.StatusCode {
		case 301, 302, 303, 307, 308:
			res.Body.Close()
			next, err := res.Location()
			if err != nil {
				return responseFrame{}, errInvalid
			}
			if res.StatusCode == 303 || res.StatusCode == 301 || res.StatusCode == 302 {
				q.Method, q.Body = "GET", ""
			}
			if next.Host != u.Host {
				if q.Body != "" {
					return responseFrame{}, errInvalid
				}
				authorized = false
				q.Headers = nil
			}
			u = next
		default:
			defer res.Body.Close()
			body, err := responseBody(res, remaining)
			return responseFrame{authorized: authorized, Status: res.StatusCode, Body: body}, err
		}
	}
	return responseFrame{}, errInvalid
}

func responseBody(res *http.Response, remaining *int64) ([]byte, error) {
	if *remaining <= 0 {
		return nil, errInvalid
	}
	raw, err := readLimit(res.Body, responseLimit)
	if err != nil {
		return nil, err
	}
	var reader io.Reader = bytes.NewReader(raw)
	switch strings.ToLower(res.Header.Get("Content-Encoding")) {
	case "", "identity":
	case "gzip":
		z, err := gzip.NewReader(reader)
		if err != nil {
			return nil, err
		}
		defer z.Close()
		reader = z
	default:
		return nil, errInvalid
	}
	b, err := readLimit(reader, min(responseLimit, *remaining))
	*remaining -= int64(len(b))
	return b, err
}
