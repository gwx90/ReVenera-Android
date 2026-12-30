package main

import (
	"context"
	"encoding/json"
	"fmt"
	"maps"
	"net/http"
	"os"
	"os/exec"
	"strings"
	"syscall"
	"testing"
	"time"
)

const five = `{"registration":"dddddddddddddddddddddd","sources":{
 "picacg":{"ids":["aaaaaaaaaaaaaaaaaaaaaaaa"],"token":"xxxxxxxxxxxxxxxx"},
 "copy_manga":{"ids":["comic-1"],"token":"abc+/="},
 "baihehui":{"ids":["123"],"token":""},
 "jm":{"ids":["45"],"token":""},
 "ehentai":{"ids":["123/abc1234567"],"token":""}
}}`

func (f *fixture) nextPoll(t *testing.T) {
	t.Helper()
	f.change(t, func(s *state) {
		for _, src := range s.Sources {
			for _, b := range src.Books {
				b.Due = 0
			}
		}
	})
	if err := f.poll(t.Context(), 0); err != nil {
		t.Fatal(err)
	}
}

func TestFiveSourceDiff(t *testing.T) {
	f := newFixture(t, "")
	f.post(t, "/v2/sync", five, 200)
	version := int64(7)
	f.fetch = func(ctx context.Context, key, id, token string) (int64, int) {
		if !validEntry(key, []string{id}, token) {
			t.Fatal("invalid job")
		}
		return version, 200
	}
	f.nextPoll(t)
	if len(f.read(t).report(false)["changes"].(result)) != 0 {
		t.Fatal("alert on first fetch")
	}
	before := time.Now().Unix()
	version = 8
	f.nextPoll(t)
	version = 6
	f.nextPoll(t)
	s := f.read(t)
	changes := s.report(false)["changes"].(result)
	if len(changes) != 5 || len(s.Outbox) != 0 || len(s.jobs(time.Now().Unix())) != 0 {
		t.Fatal("wrong poll results")
	}
	for key, src := range s.Sources {
		for id, b := range src.Books {
			mark := changes[key].(map[string]int64)[id]
			if mark < before || mark > time.Now().Unix() || b.Version != 8 {
				t.Fatal("regressed revision or invalid seconds")
			}
		}
	}
}

// A push carries only a count. Android locates each update through /v2/sync.
func TestSourceMarkers(t *testing.T) {
	for _, item := range []struct{ key, id, token string }{
		{"baihehui", "123", ""}, {"copy_manga", "comic-1", "abc+/="},
		{"picacg", "aaaaaaaaaaaaaaaaaaaaaaaa", "xxxxxxxxxxxxxxxx"},
		{"jm", "45", ""}, {"ehentai", "123/abc1234567", ""},
	} {
		t.Run("poll/"+item.key, func(t *testing.T) { checkSourceMarker(t, "", item.key, item.id, item.token) })
		t.Run("fcm/"+item.key, func(t *testing.T) { checkSourceMarker(t, "test-123", item.key, item.id, item.token) })
	}
}

func checkSourceMarker(t *testing.T, project, key, id, token string) {
	f := newFixture(t, project)
	pushes := 0
	if project != "" {
		f.fcm, _ = testFCMSender(t)
		f.fcm.client.Transport = fcmTransport(func(req *http.Request) (*http.Response, error) {
			defer req.Body.Close()
			if req.URL.String() == fcmOAuthURL {
				return fcmReply(200, fcmOAuthOK)
			}
			var env struct {
				Message struct {
					FID  string
					Data map[string]string
				}
			}
			if json.NewDecoder(req.Body).Decode(&env) != nil {
				t.Fatal("invalid FCM body")
			}
			data := env.Message.Data
			want := message(f.secret, "follow_v1", data["eventId"], 1)
			if env.Message.FID != fid || !maps.Equal(data, want) {
				t.Fatal("expected one signed four-field update")
			}
			pushes++
			return fcmReply(200, fcmSendOK)
		})
	}
	raw := fmt.Sprintf(`{"registration":%q,"sources":{%q:{"ids":[%q],"token":%q}}}`, fid, key, id, token)
	marker := func() float64 {
		t.Helper()
		reply := f.post(t, "/v2/sync", raw, 200)
		if project != "" && reply["issues"] != nil {
			t.Fatal("unexpected FCM issues field")
		}
		changes, _ := reply["changes"].(map[string]any)
		ids, _ := changes[key].(map[string]any)
		seconds, _ := ids[id].(float64)
		return seconds
	}

	version := int64(100)
	f.fetch = func(context.Context, string, string, string) (int64, int) { return version, 200 }
	f.post(t, "/v2/sync", raw, 200)
	f.nextPoll(t)
	baseline := f.read(t).Sources[key].Books[id]
	if baseline.Checked == 0 || baseline.Changed != 0 || marker() != 0 || pushes != 0 {
		t.Fatal("baseline triggered an update")
	}

	before := time.Now().Unix()
	version++
	f.nextPoll(t)
	changed := f.read(t).Sources[key].Books[id].Changed
	if got := marker(); changed < before || changed > time.Now().Unix() || got != float64(changed) {
		t.Fatalf("change timestamp: stored %d, returned %v after %d push(es)", changed, got, pushes)
	}
	if project != "" && pushes != 1 {
		t.Fatal("update must send exactly one notification")
	}
	f.nextPoll(t)
	if marker() != float64(changed) || (project != "" && pushes != 1) {
		t.Fatal("unchanged version created another update")
	}
	if f.post(t, "/v1/status", "{}", 200)["changes"] != nil {
		t.Fatal("status exposed book markers")
	}

	f.post(t, "/v2/sync", syncEmpty, 200)
	s := f.read(t)
	if s.Registration != fid || len(s.Sources) != 0 || len(s.Outbox) != 0 || marker() != 0 {
		t.Fatal("empty sync retained a marker or lost device binding")
	}
}

func TestRevokeDuringFetch(t *testing.T) {
	const withToken = `{"registration":"dddddddddddddddddddddd","sources":{"copy_manga":{"ids":["comic"],"token":"old-token"}}}`
	for _, restore := range []bool{false, true} {
		f := newFixture(t, "")
		f.post(t, "/v2/sync", withToken, 200)
		started, resume := make(chan struct{}), make(chan struct{})
		f.fetch = func(ctx context.Context, key, id, token string) (int64, int) {
			close(started)
			<-resume
			return 0, 401
		}
		done := make(chan error, 1)
		go func() { done <- f.poll(t.Context(), 0) }()
		<-started
		f.post(t, "/v2/sync", strings.Replace(withToken, "old-token", "", 1), 200)
		if f.read(t).Sources["copy_manga"].Token != "" {
			t.Fatal("token not revoked")
		}
		if restore {
			f.post(t, "/v2/sync", syncEmpty, 200)
			f.post(t, "/v2/sync", withToken, 200)
		}
		close(resume)
		if err := <-done; err != nil {
			t.Fatal(err)
		}
		src := f.read(t).Sources["copy_manga"]
		if src.Expired || src.Books["comic"].Failure != nil {
			t.Fatal("stale 401 overwrote new job")
		}
	}
}

func TestBatchFairnessRateLimitAndAuthRecovery(t *testing.T) {
	f := newFixture(t, "")
	ids := make([]string, 25)
	for i := range ids {
		ids[i] = fmt.Sprint(i + 1)
	}
	f.change(t, func(s *state) {
		s.sync(fid, map[string]subscription{"jm": {ids, ""}, "copy_manga": {[]string{"b", "a"}, "old"}, "baihehui": {[]string{"2"}, ""}}, 1)
	})
	calls := map[string]int{}
	f.fetch = func(ctx context.Context, key, id, token string) (int64, int) {
		calls[key]++
		switch key {
		case "jm":
			return 0, 429
		case "copy_manga":
			return 0, 401
		}
		return 0, 502
	}
	now := time.Now().Unix()
	if len(f.read(t).jobs(now)) != 20 {
		t.Fatal("batch bound")
	}
	f.nextPoll(t)
	s := f.read(t)
	if calls["jm"] != 1 || calls["copy_manga"] != 1 || calls["baihehui"] != 1 {
		t.Fatal("job scheduling", calls)
	}
	if s.report(false)["issues"].(result)["copy_manga"] != "login" || s.Sources["baihehui"].Books["2"].Due < now+retry {
		t.Fatal("session/backoff")
	}
	for _, b := range s.Sources["jm"].Books {
		if b.Due < now+interval {
			t.Fatal("source-wide rate limit")
		}
	}
	s.sync(fid, map[string]subscription{"copy_manga": {[]string{"a", "b"}, ""}}, now)
	if len(s.jobs(now)) != 2 {
		t.Fatal("revocation did not reactivate public fetches")
	}
}

func TestOutboxRetrySameEventAndPollFallback(t *testing.T) {
	f := newFixture(t, "")
	messages := make(chan map[string]string, 2)
	f.web = pushServer(t, func(w http.ResponseWriter, req *http.Request) {
		var m map[string]string
		if err := json.NewDecoder(req.Body).Decode(&m); err != nil || req.Header.Get("TTL") != "86400" {
			t.Error("bad payload")
		}
		messages <- m
		if len(messages) == 1 {
			w.WriteHeader(503)
		}
	})
	f.post(t, "/v2/sync", five, 200)
	f.post(t, "/v2/push-endpoint", upBody, 200)
	version := int64(1)
	f.fetch = func(context.Context, string, string, string) (int64, int) { return version, 200 }
	f.nextPoll(t)
	version++
	f.nextPoll(t)
	s := f.read(t)
	if len(s.Outbox) != 1 || len(messages) != 1 {
		t.Fatal("batch must coalesce")
	}
	for _, e := range s.Outbox {
		if e.Retry < time.Now().Unix()+retry-2 {
			t.Fatal("early retry")
		}
	}
	version++
	f.nextPoll(t)
	s = f.read(t)
	if s.Sources["jm"].Books["45"].Version != version || len(messages) != 1 {
		t.Fatal("downgrade to polling blocked")
	}
	f.change(t, func(s *state) {
		for id := range s.Outbox {
			s.Outbox[id] = event{}
		}
	})
	if err := f.deliver(t.Context()); err != nil {
		t.Fatal(err)
	}
	if len(messages) != 2 {
		t.Fatal("no retry")
	}
	a, b := <-messages, <-messages
	if a["count"] != "5" || a["eventId"] != b["eventId"] || a["signature"] != b["signature"] || len(f.read(t).Outbox) != 0 {
		t.Fatal("retry mismatch")
	}
}

func TestUnsubscribeDuringDelivery(t *testing.T) {
	f := newFixture(t, "")
	f.web = pushServer(t, func(w http.ResponseWriter, req *http.Request) {
		if f.request("POST", "/v2/sync", syncEmpty).Code != 200 {
			t.Error("cannot revoke")
		}
		w.WriteHeader(503)
	})
	f.post(t, "/v2/sync", five, 200)
	f.post(t, "/v2/push-endpoint", upBody, 200)
	f.fetch = func(ctx context.Context, key, id, token string) (int64, int) {
		if key == "picacg" {
			return 0, 401
		}
		return 1, 200
	}
	f.nextPoll(t)
	s := f.read(t)
	if len(s.Outbox) != 0 || len(s.Sources) != 0 || s.Registration != fid {
		t.Fatal("late failure restored subscriptions")
	}
}

func TestCLIWorkerLock(t *testing.T) {
	if os.Getenv("RELAY_TEST_CHILD") == "yes" {
		if run(t.Context(), []string{"poll"}) == nil {
			t.Fatal("second worker admitted")
		}
		if err := run(t.Context(), []string{"unpair"}); err != nil {
			t.Fatal(err)
		}
		return
	}
	f := newFixture(t, "")
	t.Setenv("RELAY_DATA", f.db.dir)
	t.Setenv("RELAY_FCM_DIR", "")
	t.Setenv("RELAY_LISTEN", ":8787")
	f.post(t, "/v2/sync", syncEmpty, 200)
	lock, err := f.db.lock("worker.lock", syscall.LOCK_NB)
	if err != nil {
		t.Fatal(err)
	}
	defer lock.Close()
	cmd := exec.CommandContext(t.Context(), os.Args[0], "-test.run=^TestCLIWorkerLock$")
	cmd.Env = append(os.Environ(), "RELAY_TEST_CHILD=yes")
	if err := cmd.Run(); err != nil {
		t.Fatal(err)
	}
	if f.read(t).Secret == f.secret {
		t.Fatal("CLI rotation lost")
	}
	if err := lock.Close(); err != nil {
		t.Fatal(err)
	}
	if err := run(t.Context(), []string{"poll"}); err != nil {
		t.Fatal(err)
	}
}

func TestBuiltInRateLimitOnReplacement(t *testing.T) {
	s := &state{}
	s.sync(fid, map[string]subscription{"jm": {[]string{"1"}, ""}}, 1)
	s.jobs(1)[0].record(s, 1, 0, 429, "", "")
	s.sync(fid, map[string]subscription{"jm": {[]string{"2"}, ""}}, 2)
	if len(s.jobs(interval)) != 0 || len(s.jobs(interval+1)) != 1 {
		t.Fatal("replacement bypassed cooldown")
	}
}
