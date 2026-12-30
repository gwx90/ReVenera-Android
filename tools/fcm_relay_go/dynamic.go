package main

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

var (
	dynamicKey     = regexp.MustCompile("^[A-Za-z0-9_]{1,80}$")
	dynamicVersion = regexp.MustCompile("^[A-Za-z0-9_.-]{1,64}$")
	dynamicID      = regexp.MustCompile("^[A-Za-z0-9_~-][A-Za-z0-9_.~-]{0,149}$")
	headerValue    = regexp.MustCompile("^[ -~]+$")
)

type scriptRef struct {
	Version string `json:"version"`
	SHA     string `json:"sha256"`
}
type scriptPolicy struct {
	scriptRef
	Hosts []string `json:"hosts"`
}
type dynamicEntry struct {
	scriptRef
	IDs           []string
	Token, Cookie string
}
type dynamicSnapshot struct {
	Registration string
	Revision     int64
	Entries      map[string]dynamicEntry
}

func parseDynamic(body object) (*dynamicSnapshot, bool) {
	d := &dynamicSnapshot{Entries: map[string]dynamicEntry{}}
	d.Registration, _ = body.text("registration")
	var raws []json.RawMessage
	if len(body) != 3 || !registrationID.MatchString(d.Registration) ||
		json.Unmarshal(body["revision"], &d.Revision) != nil || d.Revision <= 0 ||
		json.Unmarshal(body["entries"], &raws) != nil || raws == nil || len(raws) > 500 {
		return nil, false
	}
	total := 0
	for _, raw := range raws {
		o := parseObject(raw)
		key, _ := o.text("key")
		var e dynamicEntry
		e.Version, _ = o.text("version")
		e.SHA, _ = o.text("sha256")
		if !dynamicKey.MatchString(key) || key == "__proto__" || sourceIDs[key] != nil || d.Entries[key].IDs != nil ||
			!dynamicVersion.MatchString(e.Version) || !hex64.MatchString(e.SHA) ||
			json.Unmarshal(o["ids"], &e.IDs) != nil || e.IDs == nil {
			return nil, false
		}
		total += len(e.IDs)
		if total > 500 {
			return nil, false
		}
		slices.Sort(e.IDs)
		for i, id := range e.IDs {
			if !dynamicID.MatchString(id) || i > 0 && id == e.IDs[i-1] {
				return nil, false
			}
		}
		for field, dst := range map[string]*string{"token": &e.Token, "cookie": &e.Cookie} {
			if _, ok := o[field]; ok {
				*dst, _ = o.text(field)
				if len(e.IDs) == 0 || len(*dst) > 4096 || !headerValue.MatchString(*dst) {
					return nil, false
				}
				delete(o, field)
			}
		}
		if len(o) != 4 {
			return nil, false
		}
		d.Entries[key] = e
	}
	return d, true
}

// The local manifest is the administrator's trust anchor. The client never
// supplies filenames, network destinations, a manifest or executable bytes.
func trustedScript(dir, key string, ref scriptRef) (string, []string, error) {
	if dir == "" || !dynamicKey.MatchString(key) {
		return "", nil, errInvalid
	}
	root, err := os.OpenRoot(dir)
	if err != nil {
		return "", nil, err
	}
	defer root.Close()
	read := func(name string, n int64) ([]byte, error) {
		f, err := root.Open(name)
		if err != nil {
			return nil, err
		}
		defer f.Close()
		info, err := f.Stat()
		if err != nil {
			return nil, err
		}
		if !info.Mode().IsRegular() {
			return nil, errInvalid
		}
		return readLimit(f, n)
	}
	manifest, err := read("manifest.json", 64<<10)
	if err != nil {
		return "", nil, err
	}
	raw := parseObject(manifest)[key]
	var policy scriptPolicy
	if len(parseObject(raw)) != 3 || json.Unmarshal(raw, &policy) != nil || policy.scriptRef != ref || len(policy.Hosts) == 0 {
		return "", nil, errInvalid
	}
	for _, h := range policy.Hosts {
		u, err := pushURL("https://" + h)
		if err != nil || h != u.Hostname() || strings.ToLower(h) != h || strings.Contains(h, ":") {
			return "", nil, errInvalid
		}
	}
	data, err := read(key+".js", 1<<20)
	if err != nil {
		return "", nil, err
	}
	if !utf8.Valid(data) || digest(data) != ref.SHA {
		return "", nil, errInvalid
	}
	return string(data), policy.Hosts, nil
}

// Perform bounded filesystem reads before taking the state lock.
func (r *relay) dynamicSync(d *dynamicSnapshot) func(*state) (int, result, bool) {
	raw, _ := json.Marshal(d) // sorted map keys and ids make replay independent of JSON order
	hash := digest(raw)
	trusted := map[string]bool{}
	for key, e := range d.Entries {
		_, _, err := trustedScript(r.trustedDir, key, e.scriptRef)
		trusted[key] = err == nil
	}
	return func(s *state) (int, result, bool) {
		if s.Registration != "" && s.Registration != d.Registration ||
			d.Revision < s.DynamicRevision || d.Revision == s.DynamicRevision && hash != s.DynamicHash {
			return 409, nil, false
		}
		replay := d.Revision == s.DynamicRevision
		next := map[string]*source{}
		pending := map[string]scriptRef{}
		accepted := []string{}
		issues, changes := result{}, result{}
		for key, e := range d.Entries {
			old := s.Dynamic[key]
			if !trusted[key] || replay && old == nil {
				// Metadata alone cannot authorize a job, even after a policy change.
				pending[key] = e.scriptRef
				issues[key] = "source_untrusted"
				continue
			}
			src := &source{Script: e.scriptRef, Token: e.Token, Cookie: e.Cookie, Books: map[string]*book{}}
			if old != nil {
				src.RateLimitedUntil = old.RateLimitedUntil
			}
			keep := old != nil && old.Script == e.scriptRef && old.Token == e.Token && old.Cookie == e.Cookie
			if keep {
				src.Expired = old.Expired
			}
			marks := map[string]int64{}
			failed := 0
			for _, id := range e.IDs {
				var b *book
				if keep {
					b = old.Books[id]
				}
				if b == nil {
					s.NextJob++
					b = &book{Job: s.NextJob, Due: src.RateLimitedUntil}
				}
				src.Books[id] = b
				if b.Changed != 0 {
					marks[id] = b.Changed
				}
				if b.Failure != nil {
					failed++
				}
			}
			if src.Expired {
				issues[key] = "login"
			} else if failed > 0 && failed == len(e.IDs) {
				// A source issue triggers client withdrawal. Partial failures retry per book.
				issues[key] = "check_failed"
			}
			if len(marks) > 0 {
				changes[key] = marks
			}
			next[key] = src
			accepted = append(accepted, key)
		}
		slices.Sort(accepted)
		now := time.Now().Unix()
		write := s.Synced != now || !replay || len(next) != len(s.Dynamic) || len(pending) != len(s.PendingTrust)
		s.Synced = now
		s.PendingTrust = pending
		s.Dynamic, s.Registration, s.DynamicRevision, s.DynamicHash = next, d.Registration, d.Revision, hash
		s.pruneEvents()
		return 200, result{"revision": d.Revision, "accepted": accepted, "changes": changes, "issues": issues}, write
	}
}

func (s *state) sourceFor(key string) *source {
	if src := s.Sources[key]; src != nil {
		return src
	}
	return s.Dynamic[key]
}

func (s *state) allSources(yield func(string, *source) bool) {
	for _, group := range []map[string]*source{s.Sources, s.Dynamic} {
		for k, v := range group {
			if !yield(k, v) {
				return
			}
		}
	}
}

// One poll loop, serialized with snapshot commits to close the gap between
// checking a job's serial and registering its cancellation function.
type activeCheck struct {
	sync.Mutex
	job    job
	cancel context.CancelFunc
}

func (r *relay) stopRevoked() {
	r.active.Lock()
	defer r.active.Unlock()
	if r.active.cancel == nil {
		return
	}
	s, err := r.db.snapshot()
	if err != nil || r.active.job.current(s, 1<<63-1) == nil {
		r.active.cancel()
	}
}

func (r *relay) checkDynamic(parent context.Context, j job) (string, int) {
	ctx, cancel := context.WithTimeout(parent, checkTimeout)
	defer cancel()
	r.active.Lock()
	r.active.job, r.active.cancel = j, cancel
	r.active.Unlock()
	defer func() { r.active.Lock(); r.active.cancel = nil; r.active.Unlock() }()
	s, err := r.db.snapshot()
	if err != nil || j.current(s, 1<<63-1) == nil {
		return "", 0
	}
	src := s.Dynamic[j.key]
	js, hosts, err := trustedScript(r.trustedDir, j.key, src.Script)
	if errors.Is(err, os.ErrNotExist) || errors.Is(err, errInvalid) {
		return "", sourceUntrusted
	}
	if err != nil {
		return "", 0
	}
	return r.runScript(ctx, scriptInput{j.key, src.Script.Version, j.id, js}, hosts, src)
}
