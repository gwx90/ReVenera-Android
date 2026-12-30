package main

import (
	"context"
	"encoding/hex"
	"encoding/json"
	"sort"
	"strconv"
	"time"
)

const (
	sourceUntrusted = -1 // Local policy rejection, distinct from a failed check (0).
	interval        = 1800
	retry           = 300
)

func (s *state) canPush() bool {
	return s.Registration != "" && (s.Project != "" || s.Endpoint.URL != "")
}

func (s *state) dropEvents() {
	clear(s.Outbox)
	for _, src := range s.allSources {
		for _, b := range src.Books {
			b.Pending = ""
		}
	}
}

func message(secret, kind, id string, count int) map[string]string {
	n := strconv.Itoa(count)
	key, _ := hex.DecodeString(secret) // hex64 checked when opening state
	sig := mac(key, []byte(kind+"\n"+id+"\n"+n))
	return map[string]string{"kind": kind, "eventId": id, "count": n, "signature": hex.EncodeToString(sig)}
}

func (r *relay) send(ctx context.Context, s *state, kind, id string, count int) error {
	data := message(s.Secret, kind, id, count)
	ttl := 86400
	if kind == "follow_v1" && count == 0 {
		ttl = 60
	}
	if r.fcm != nil {
		return r.fcm.send(ctx, s.Registration, data, ttl)
	}
	b, _ := json.Marshal(data)
	return r.web.send(ctx, s.Endpoint, b, ttl, r.db.vapid)
}

type job struct {
	key, id string
	serial  uint64
	due     int64
	rank    int
}

func (j job) current(s *state, now int64) *book {
	src := s.sourceFor(j.key)
	if src == nil || src.Expired {
		return nil
	}
	b := src.Books[j.id]
	if b == nil || b.Job != j.serial || b.Due > now || b.Pending != "" && s.Project != "" {
		return nil
	}
	return b
}

// Keep a large source from taking every slot: sort by due time, then interleave.
func (s *state) jobs(now int64) []job {
	var jobs []job
	for key, src := range s.allSources {
		for id, b := range src.Books {
			j := job{key: key, id: id, serial: b.Job, due: b.Due}
			if j.current(s, now) != nil {
				jobs = append(jobs, j)
			}
		}
	}
	sort.Slice(jobs, func(i, j int) bool {
		if jobs[i].due != jobs[j].due {
			return jobs[i].due < jobs[j].due
		}
		return jobs[i].serial < jobs[j].serial
	})
	ranks := map[string]int{}
	for i, j := range jobs {
		jobs[i].rank = ranks[j.key]
		ranks[j.key]++
	}
	sort.SliceStable(jobs, func(i, j int) bool { return jobs[i].rank < jobs[j].rank })
	return jobs[:min(20, len(jobs))]
}

func (j job) record(s *state, now, version int64, status int, batch, marker string) bool {
	b := j.current(s, now)
	if b == nil {
		return false
	}
	src := s.sourceFor(j.key)
	if status == sourceUntrusted {
		delete(s.Dynamic, j.key)
		if s.PendingTrust == nil {
			s.PendingTrust = map[string]scriptRef{}
		}
		s.PendingTrust[j.key] = src.Script
		s.pruneEvents()
		return true
	}
	if status != 200 {
		b.Failure = &status
		b.Due = now + retry
		if status == 429 {
			src.RateLimitedUntil = now + interval
			for _, other := range src.Books {
				other.Due = max(other.Due, src.RateLimitedUntil)
			}
		} else if status == 401 && (src.Token != "" || src.Cookie != "") {
			src.Expired = true
			if s.canPush() {
				s.Outbox[randomHex(16)] = event{Session: j.key}
			}
		}
		return true
	}
	changed := version > b.Version
	if marker != "" {
		changed = b.Marker != marker
		b.Marker = marker
	}
	if b.Checked != 0 && changed {
		b.Changed = now
		// A failed distributor must not block the poll fallback. Keep one
		// outstanding event per book until it is acknowledged or revoked.
		if s.canPush() && b.Pending == "" {
			b.Pending = batch
			s.Outbox[batch] = event{}
		}
	}
	b.Version, b.Checked, b.Failure, b.Due = max(b.Version, version), now, nil, now+interval
	return true
}

func (r *relay) poll(ctx context.Context, spacing time.Duration) error {
	first, err := r.db.snapshot()
	if err != nil {
		return err
	}
	batch := randomHex(16)
	for i, j := range first.jobs(time.Now().Unix()) {
		if i > 0 && spacing > 0 {
			select {
			case <-ctx.Done():
				return ctx.Err()
			case <-time.After(spacing):
			}
		}
		s, err := r.db.snapshot()
		if err != nil {
			return err
		}
		if j.current(s, time.Now().Unix()) == nil {
			continue
		}
		var version int64
		var marker string
		var status int
		if src := s.Sources[j.key]; src != nil {
			version, status = r.fetch(ctx, j.key, j.id, src.Token)
		} else {
			marker, status = r.checkDynamic(ctx, j)
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		err = r.db.update(func(s *state) bool {
			return j.record(s, time.Now().Unix(), version, status, batch, marker)
		})
		if err != nil {
			return err
		}
	}
	return r.deliver(ctx)
}

func (r *relay) deliver(ctx context.Context) error {
	first, err := r.db.snapshot()
	if err != nil {
		return err
	}
	var ids []string
	now := time.Now().Unix()
	for id, e := range first.Outbox {
		if e.Retry <= now {
			ids = append(ids, id)
		}
	}
	sort.Slice(ids, func(i, j int) bool { return first.Outbox[ids[i]].Retry < first.Outbox[ids[j]].Retry })
	for _, id := range ids[:min(5, len(ids))] {
		s, err := r.db.snapshot()
		if err != nil {
			return err
		}
		e, ok := s.Outbox[id]
		if !ok || !s.canPush() {
			continue
		}
		kind := "follow_v1"
		if e.Session != "" {
			kind = "session_v1"
		}
		sendErr := r.send(ctx, s, kind, id, s.counts()[id])
		if ctx.Err() != nil {
			return ctx.Err()
		}
		err = r.db.update(func(cur *state) bool {
			if _, ok := cur.Outbox[id]; !ok || s.Registration != cur.Registration || s.Endpoint != cur.Endpoint {
				return false
			}
			if sendErr != nil {
				e.Retry = time.Now().Unix() + retry
				cur.Outbox[id] = e
				return true
			}
			delete(cur.Outbox, id)
			cur.Sent = time.Now().Unix()
			for _, src := range cur.allSources {
				for _, b := range src.Books {
					if b.Pending == id {
						b.Pending = ""
					}
				}
			}
			return true
		})
		if err != nil {
			return err
		}
	}
	return nil
}
