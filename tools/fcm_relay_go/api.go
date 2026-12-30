package main

import (
	"context"
	"crypto/hmac"
	"encoding/json"
	"errors"
	"mime"
	"net/http"
	"time"
)

type relay struct {
	trustedDir, socket string
	active             activeCheck
	db                 *store
	web                webPush
	fcm                *fcmSender
	fetch              func(context.Context, string, string, string) (int64, int)
	wake               chan struct{}
}

func (r *relay) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	code, data := r.handle(req)
	if data == nil {
		data = result{}
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(data)
}

func (r *relay) handle(req *http.Request) (int, result) {
	path := req.URL.RequestURI()
	if req.Method != "POST" && !(req.Method == "DELETE" && path == "/v2/push-endpoint") {
		return 405, nil
	}
	current, err := r.db.snapshot()
	if err != nil {
		return 500, nil
	}
	if path != "/v2/pair" {
		auth := req.Header.Values("Authorization")
		if len(auth) != 1 || !hmac.Equal([]byte(auth[0]), []byte("Bearer "+current.Secret)) {
			return 403, nil
		}
	}
	typ, _, _ := mime.ParseMediaType(req.Header.Get("Content-Type"))
	if typ != "application/json" || req.ContentLength < 0 || req.ContentLength > 98304 || len(req.TransferEncoding) != 0 {
		return 400, nil
	}
	raw, err := readLimit(req.Body, 98304)
	if err != nil || int64(len(raw)) != req.ContentLength {
		return 400, nil
	}
	body := parseObject(raw)
	if body == nil {
		return 400, nil
	}

	status := 200
	var response result
	var apply func(*state) bool
	switch path {
	case "/v2/capabilities":
		if len(body) != 0 {
			return 400, nil
		}
		return 200, result{
			"builtIns":             []string{"picacg", "copy_manga", "baihehui", "jm", "ehentai"},
			"sourceRegistrationV1": true,
			"dynamicSourcesV1":     r.trustedDir != "",
		}
	case "/v2/dynamic-sync":
		d, ok := parseDynamic(body)
		if !ok {
			return 400, nil
		}
		update := r.dynamicSync(d)
		apply = func(s *state) bool {
			var write bool
			status, response, write = update(s)
			return write
		}
	case "/v2/pair":
		if len(body) != 1 || body["code"] == nil {
			return 400, nil
		}
		code, _ := body.text("code")
		apply = func(s *state) bool {
			if !hex64.MatchString(code) || time.Now().Unix() >= s.Expires || !hmac.Equal([]byte(s.InviteHash), []byte(digest([]byte(code)))) {
				status = 403
				return false
			}
			s.InviteHash, s.Expires = "", 0
			if s.Registration != "" {
				status = 409
				return true
			}
			response = result{"secret": s.Secret, "transport": "poll"}
			if s.Project != "" {
				response["transport"] = "fcm"
				response["project"] = s.Project
			} else {
				response["vapid"] = s.VAPID
			}
			return true
		}
	case "/v2/sync", "/v1/sync":
		legacy := path == "/v1/sync"
		id, entries, ok := parseSync(body, legacy)
		if !ok {
			return 400, nil
		}
		apply = func(s *state) bool {
			if s.Registration != "" && s.Registration != id {
				status = 409
				return false
			}
			if old := s.Sources["picacg"]; legacy && old != nil && old.Expired && old.Token == entries["picacg"].token {
				status, response = 409, result{"expired": true}
				return false
			}
			s.sync(id, entries, time.Now().Unix())
			if legacy {
				response = result{"active": len(entries["picacg"].ids)}
			} else {
				response = s.report(false)
			}
			return true
		}
	case "/v2/push-endpoint":
		if current.Project != "" {
			return 404, nil
		}
		id, _ := body.text("registration")
		url, _ := body.text("endpoint")
		if !registrationID.MatchString(id) || url == "" || len(url) > 4096 {
			return 400, nil
		}
		if id != current.Registration {
			return 409, nil
		}
		remove := req.Method == "DELETE"
		ep := endpoint{URL: url}
		if len(body) == 4 && !remove {
			ep.P256dh, _ = body.text("p256dh")
			ep.Auth, _ = body.text("auth")
			if ep.P256dh == "" || ep.Auth == "" {
				return 400, nil
			}
		} else if len(body) != 2 {
			return 400, nil
		}
		if !remove {
			// DNS is never resolved under the state lock. A failed capability
			// negotiation must not leave notifications going to the old endpoint.
			if err := r.web.validate(req.Context(), ep); err != nil {
				if !errors.Is(err, errUnsupported) {
					return 400, nil
				}
				status = 501
				ep = endpoint{}
			}
		} else {
			ep = endpoint{}
		}
		apply = func(s *state) bool {
			if id != s.Registration || s.Endpoint != current.Endpoint {
				status = 409
				return false
			}
			if remove && s.Endpoint.URL != url {
				return false
			}
			if ep == s.Endpoint {
				return false
			}
			s.Endpoint = ep
			if ep.URL == "" {
				s.dropEvents()
			}
			return true
		}
	default:
		if len(body) != 0 {
			return 400, nil
		}
		switch path {
		case "/v1/status":
			return 200, current.report(true)
		case "/v1/unsubscribe":
			apply = func(s *state) bool { s.clearDevice(); return true }
		case "/v1/test":
			apply = func(s *state) bool {
				now := time.Now().Unix()
				if !s.canPush() {
					status, response = 409, result{"reason": "unavailable"}
					return false
				}
				if now-s.Preview < 10 {
					status, response = 409, result{"reason": "rate_limited"}
					return false
				}
				s.Preview = now
				current = s
				status = 202
				return true
			}
		default:
			return 404, nil
		}
	}
	err = r.db.update(func(s *state) bool {
		// Local unpair may have rotated the credential since authentication.
		if !hmac.Equal([]byte(current.Secret), []byte(s.Secret)) {
			status = 403
			return false
		}
		return apply(s)
	})
	if err != nil {
		return 500, nil
	}
	if status == 200 && (path == "/v2/dynamic-sync" || path == "/v1/unsubscribe") {
		r.stopRevoked()
	}
	if status == 202 {
		if r.send(req.Context(), current, "follow_v1", randomHex(16), 0) != nil {
			return 502, nil
		}
	} else if status == 200 && (path == "/v1/sync" || path == "/v2/sync" || path == "/v2/dynamic-sync") {
		select {
		case r.wake <- struct{}{}:
		default:
		}
	}
	return status, response
}
