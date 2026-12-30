package main

import (
	"encoding/json"
	"strings"
	"testing"
)

const emptyBuiltIn = `{"registration":"dddddddddddddddddddddd","sources":{"picacg":{"ids":[],"token":""}}}`

func testBothTransports(t *testing.T, check func(*testing.T, *fixture)) {
	t.Helper()
	t.Run("FOSS", func(t *testing.T) { check(t, newFixture(t, "")) })
	t.Run("FCM", func(t *testing.T) { check(t, newFixture(t, "test-123")) })
}

func withTestCredentials(entry string) string {
	return strings.Replace(entry, "{", `{"token":"private-token","cookie":"private-cookie",`, 1)
}

func TestSourceCapabilities(t *testing.T) {
	const capsPath = "/v2/capabilities"
	testBothTransports(t, func(t *testing.T, f *fixture) {
		for _, dynamic := range []bool{false, true} {
			if dynamic {
				installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
			}
			caps := f.post(t, capsPath, "{}", 200)
			if len(caps["builtIns"].([]any)) != 5 || caps["sourceRegistrationV1"] != true || caps["dynamicSourcesV1"] != dynamic {
				t.Errorf("dynamic=%v: %v", dynamic, caps)
			}
		}
	})
}

func TestSourceRegistrationCompatibility(t *testing.T) {
	testBothTransports(t, func(t *testing.T, f *fixture) {
		f.post(t, "/v1/sync", legacySync, 200)
		for _, bad := range []string{
			strings.Replace(emptyBuiltIn, "[]", "null", 1),
			strings.Replace(emptyBuiltIn, `""`, `"xxxxxxxxxxxxxxxx"`, 1),
		} {
			f.post(t, "/v2/sync", bad, 400)
		}
		reply := f.post(t, "/v2/sync", emptyBuiltIn, 200)
		src, _ := reply["sources"].(map[string]any)["picacg"].(map[string]any)
		if src["active"] != float64(0) {
			t.Fatal(reply)
		}
		s := f.read(t)
		if src := s.Sources["picacg"]; src == nil || src.Token != "" || len(src.Books) != 0 || len(s.jobs(1)) != 0 {
			t.Fatal("empty registration retained a grant")
		}
		f.post(t, "/v2/sync", syncEmpty, 200)
		if len(f.read(t).Sources) != 0 {
			t.Fatal("omission did not revoke")
		}
		f.post(t, "/v2/sync", emptyBuiltIn, 200)
		f.post(t, "/v1/sync", `{"registration":"dddddddddddddddddddddd","ids":[],"token":""}`, 200)
		if len(f.read(t).Sources) != 0 {
			t.Fatal("legacy retained registration")
		}
	})
}

func TestDynamicEmptyRegistration(t *testing.T) {
	testBothTransports(t, func(t *testing.T, f *fixture) {
		entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
		empty := strings.Replace(entry, `["book"]`, "[]", 1)
		for _, bad := range []string{
			empty + "," + empty,
			strings.Replace(empty, "[]", "null", 1),
			strings.Replace(empty, `,"ids":[]`, "", 1),
			strings.Replace(empty, "{", `{"cookie":"a=b",`, 1),
			strings.Replace(empty, "{", `{"token":"token",`, 1),
			strings.Replace(empty, "{", `{"token":"",`, 1),
			strings.Replace(empty, "{", `{"cookie":"",`, 1),
		} {
			f.post(t, dynamicPath, snapshotRequest(1, bad), 400)
		}
		f.post(t, "/v2/sync", emptyBuiltIn, 200)
		f.post(t, dynamicPath, snapshotRequest(1, withTestCredentials(entry)), 200)
		status := f.post(t, "/v1/status", "{}", 200)
		if status["active"] != float64(1) || len(status["sources"].(map[string]any)) != 2 {
			t.Error(status)
		}
		if reply := f.post(t, "/v2/sync", syncEmpty, 200); reply["active"] != float64(0) || len(reply["sources"].(map[string]any)) != 0 {
			t.Fatal("built-in sync included dynamic source", reply)
		}
		req := snapshotRequest(2, empty)
		for range 2 {
			reply := f.post(t, dynamicPath, req, 200)
			if accepted := reply["accepted"].([]any); len(accepted) != 1 || accepted[0] != "demo" || len(reply["issues"].(map[string]any)) != 0 {
				t.Fatal(reply)
			}
		}
		f.post(t, dynamicPath, snapshotRequest(2, entry), 409)
		s := f.read(t)
		if src := s.Dynamic["demo"]; src == nil || src.Token != "" || src.Cookie != "" || len(src.Books) != 0 || s.NextJob != 1 {
			t.Fatal("empty source missing or retained a grant")
		}
		other := strings.Replace(entry, "demo", "other", 1)
		reply := f.post(t, dynamicPath, snapshotRequest(3, other+","+empty), 200)
		if accepted := reply["accepted"].([]any); len(accepted) != 1 || accepted[0] != "demo" || reply["issues"].(map[string]any)["other"] != "source_untrusted" {
			t.Fatal(reply)
		}
		status = f.post(t, "/v1/status", "{}", 200)
		if sources := status["sources"].(map[string]any); len(sources) != 2 || sources["demo"].(map[string]any)["active"] != float64(0) || status["active"] != float64(0) {
			t.Fatal(status)
		}
		f.post(t, dynamicPath, snapshotRequest(4, ""), 200)
		if s := f.read(t); len(s.Dynamic)+len(s.PendingTrust) != 0 {
			t.Fatal("registration survived withdrawal")
		}
	})
}

func TestPendingTrustLifecycle(t *testing.T) {
	testBothTransports(t, func(t *testing.T, f *fixture) {
		entry := installPolicy(t, f, "demo", "1.0.0", demoJS, "example.com")
		dir := f.trustedDir
		grant := withTestCredentials(entry)
		req := snapshotRequest(1, grant)
		f.post(t, dynamicPath, req, 200)
		f.trustedDir = t.TempDir()
		checkPending := func(req string) {
			t.Helper()
			reply := f.post(t, dynamicPath, req, 200)
			if len(reply["accepted"].([]any)) != 0 || reply["issues"].(map[string]any)["demo"] != "source_untrusted" {
				t.Fatal(reply)
			}
			checkPendingTrust(t, f)
		}
		checkPending(req)
		f.trustedDir = dir
		checkPending(req)
		f.post(t, dynamicPath, snapshotRequest(2, grant), 200)
		if s := f.read(t); len(s.PendingTrust) != 0 || len(s.jobs(1)) != 1 {
			t.Fatal("fresh authorization failed")
		}
		f.trustedDir = ""
		empty := strings.Replace(entry, `["book"]`, "[]", 1)
		checkPending(snapshotRequest(3, empty))
		f.post(t, dynamicPath, snapshotRequest(4, ""), 200)
		if len(f.read(t).PendingTrust) != 0 {
			t.Fatal("omission retained metadata")
		}
		checkPending(snapshotRequest(5, empty))
		f.post(t, "/v1/unsubscribe", "{}", 200)
		f.post(t, dynamicPath, snapshotRequest(5, empty), 409)
		if len(f.read(t).PendingTrust) != 0 {
			t.Fatal("unsubscribe retained metadata")
		}
		checkPending(snapshotRequest(6, empty))
		f.change(t, func(s *state) { s.unpair() })
		if len(f.read(t).PendingTrust) != 0 {
			t.Fatal("unpair retained metadata")
		}
	})
}

func checkPendingTrust(t *testing.T, f *fixture) {
	t.Helper()
	s := f.read(t)
	if len(s.PendingTrust) != 1 || s.PendingTrust["demo"] != (scriptRef{"1.0.0", digest([]byte(demoJS))}) {
		t.Fatal("wrong pending metadata")
	}
	if len(s.Dynamic)+len(s.Outbox)+len(s.jobs(1)) != 0 {
		t.Fatal("pending source retained work")
	}
	status := f.post(t, "/v1/status", "{}", 200)
	src, _ := status["sources"].(map[string]any)["demo"].(map[string]any)
	if status["active"] != float64(0) || src["issue"] != "source_untrusted" || src["active"] != float64(0) {
		t.Fatal(status)
	}
	data, err := json.Marshal([]any{s, status})
	if err != nil || strings.Contains(string(data), "private-") || strings.Contains(string(data), `"book"`) {
		t.Fatal("retained sensitive data", err)
	}
}
