package main

import (
	"bytes"
	"encoding/json"
	"io"
	"maps"
	"regexp"
	"unicode/utf8"
)

var (
	hex64          = regexp.MustCompile("^[a-f0-9]{64}$")
	registrationID = regexp.MustCompile("^[a-zA-Z0-9_-]{22}$")
	sourceIDs      = map[string]*regexp.Regexp{
		"picacg":     regexp.MustCompile("^[0-9a-f]{24}$"),
		"copy_manga": regexp.MustCompile("^[A-Za-z0-9_-]{1,150}$"),
		"baihehui":   regexp.MustCompile("^[0-9]{1,12}$"),
		"jm":         regexp.MustCompile("^[1-9][0-9]{0,11}$"),
		"ehentai":    regexp.MustCompile("^[1-9][0-9]{0,11}/[0-9a-f]{10}$"),
	}
	picaToken = regexp.MustCompile("^[A-Za-z0-9._~-]+$")
	copyToken = regexp.MustCompile("^[A-Za-z0-9._~+/=-]+$")
)

func validEntry(key string, ids []string, token string) bool {
	re := sourceIDs[key]
	if re == nil || ids == nil || len(ids) > 500 || len(token) > 4096 || (len(ids) == 0 && token != "") {
		return false
	}
	seen := make(map[string]bool, len(ids))
	for _, id := range ids {
		if seen[id] || !re.MatchString(id) {
			return false
		}
		seen[id] = true
	}
	switch key {
	case "picacg":
		return len(ids) == 0 || len(token) >= 16 && picaToken.MatchString(token)
	case "copy_manga":
		return token == "" || copyToken.MatchString(token)
	default:
		return token == ""
	}
}

type object map[string]json.RawMessage

// Avoid encoding/json's case folding, null-to-zero conversion and last-key-wins.
func parseObject(raw []byte) object {
	if !utf8.Valid(raw) {
		return nil
	}
	d := json.NewDecoder(bytes.NewReader(raw))
	if t, err := d.Token(); err != nil || t != json.Delim('{') {
		return nil
	}
	obj := object{}
	for d.More() {
		t, err := d.Token()
		k, ok := t.(string)
		var v json.RawMessage
		if err != nil || !ok || obj[k] != nil || d.Decode(&v) != nil {
			return nil
		}
		obj[k] = v
	}
	if t, err := d.Token(); err != nil || t != json.Delim('}') {
		return nil
	}
	if _, err := d.Token(); err != io.EOF {
		return nil
	}
	return obj
}

func (o object) text(key string) (string, bool) {
	var s string
	b := o[key]
	ok := len(b) > 0 && b[0] == '"' && json.Unmarshal(b, &s) == nil
	return s, ok
}

type subscription struct {
	ids   []string
	token string
}

func parseSync(o object, legacy bool) (string, map[string]subscription, bool) {
	id, _ := o.text("registration")
	if !registrationID.MatchString(id) {
		return "", nil, false
	}
	if legacy {
		if len(o) != 3 {
			return "", nil, false
		}
		delete(o, "registration")
	} else {
		if len(o) != 2 {
			return "", nil, false
		}
		o = parseObject(o["sources"])
		if o == nil {
			return "", nil, false
		}
	}
	entries := make(map[string]subscription, len(o))
	total := 0
	add := func(key string, entry object) bool {
		tok, ok := entry.text("token")
		var ids []string
		if !ok || len(entry) != 2 || json.Unmarshal(entry["ids"], &ids) != nil || !validEntry(key, ids, tok) {
			return false
		}
		total += len(ids)
		if !legacy || len(ids) > 0 {
			entries[key] = subscription{ids, tok}
		}
		return total <= 500
	}
	if legacy {
		return id, entries, add("picacg", o)
	}
	for key, raw := range o {
		if !add(key, parseObject(raw)) {
			return "", nil, false
		}
	}
	return id, entries, true
}

type result map[string]any

func (s *state) sync(id string, entries map[string]subscription, now int64) {
	// A full snapshot. Preserve baselines for retained books, invalidate all
	// outstanding fetches whose token or membership changed, even on re-add.
	next := make(map[string]*source, len(entries))
	for key, entry := range entries {
		old := s.Sources[key]
		src := &source{Token: entry.token, Books: map[string]*book{}}
		next[key] = src
		if old == nil {
			old = &source{}
		}
		src.RateLimitedUntil = old.RateLimitedUntil
		changed := old.Token != src.Token
		src.Expired = old.Expired && !changed
		for _, id := range entry.ids {
			b := old.Books[id]
			if b == nil || changed {
				s.NextJob++
				if b == nil {
					b = &book{}
				}
				b.Job = s.NextJob
				if b.Failure != nil {
					b.Due, b.Failure = 0, nil
				}
				b.Due = max(b.Due, src.RateLimitedUntil)
			}
			src.Books[id] = b
		}
	}
	s.Sources = next
	s.Registration, s.Synced = id, now
	s.pruneEvents()
}

func (s *state) pruneEvents() {
	counts := s.counts()
	for id, e := range s.Outbox {
		if e.Session != "" {
			if src := s.sourceFor(e.Session); src != nil && src.Expired {
				continue
			}
		} else if counts[id] > 0 {
			continue
		}
		delete(s.Outbox, id)
	}
}

func (s *state) counts() map[string]int {
	counts := map[string]int{}
	for _, src := range s.allSources {
		for _, b := range src.Books {
			if b.Pending != "" {
				counts[b.Pending]++
			}
		}
	}
	return counts
}

func nonzero(t int64) any {
	if t == 0 {
		return nil
	}
	return t
}

func (s *state) report(status bool) result {
	active, failed, initialized := 0, 0, 0
	var checked int64
	var lastError *int
	var due *int64
	expired := false
	sources, issues, changes := result{}, result{}, result{}
	reported := maps.All(s.Sources)
	if status {
		reported = s.allSources
		for key := range s.PendingTrust {
			sources[key] = result{"active": 0, "issue": "source_untrusted"}
		}
	}
	for key, src := range reported {
		n := 0
		marks := map[string]int64{}
		if src.Expired {
			issues[key] = "login"
			expired = true
		}
		for id, b := range src.Books {
			active++
			if b.Checked != 0 {
				initialized++
			}
			checked = max(checked, b.Checked)
			if due == nil || b.Due < *due {
				due = &b.Due
			}
			if b.Failure != nil {
				failed++
				n++
				if lastError == nil || *b.Failure > *lastError {
					lastError = b.Failure
				}
			}
			if !status && b.Changed != 0 {
				marks[id] = b.Changed
			}
		}
		if len(marks) > 0 {
			changes[key] = marks
		}
		sources[key] = result{"active": len(src.Books), "failed": n, "expired": src.Expired}
	}
	if status {
		return result{"active": active, "sources": sources, "initialized": initialized, "lastCheck": nonzero(checked), "failed": failed,
			"nextCheck": due, "registered": s.Registration != "", "expired": expired, "lastSync": nonzero(s.Synced),
			"lastSent": nonzero(s.Sent), "lastError": lastError, "pending": len(s.Outbox)}
	}
	r := result{"active": active, "sources": sources}
	if s.Project == "" {
		r["issues"] = issues
	}
	if s.Project == "" || len(changes) > 0 {
		r["changes"] = changes
	}
	return r
}
