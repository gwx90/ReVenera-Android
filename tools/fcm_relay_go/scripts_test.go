package main

import (
	"encoding/json"
	"fmt"
	"maps"
	"net/http"
	"os"
	"strings"
	"sync/atomic"
	"testing"
)

// Real upstream scripts are not redistributed. README pins the revision and
// each digest is checked before a single byte is passed to the child.
func TestRealScriptPolling(t *testing.T) {
	for _, tc := range []struct{ dir, key, file, version, host, hash string }{
		{"real", "baozi", "baozi", "1.1.6", "cn.bzmgcn.com", "6ccb52e7734e54c6dfcfcb9729adb46409f1e5c9d83bbda54313b066013e4255"},
		{"real", "manga_dex", "manga_dex", "1.2.0", "api.mangadex.org", "c8beb84262da8fa3922ff0392fc2f79f03ee36ae08933d10571172ef6c8ce21d"},
		{"real", "Komiic", "komiic", "1.0.3", "komiic.com", "a467325b6be833afc676099e66563a9af849641ef9e548d1f2304cd2d883d1e8"},
		{"community", "baozi", "baozi", "1.1.9", "cn.bzmgcn.com", "5be0bab82e4ec66240213d50c6f7c6529f1ef930d3585861a0e3a7198d81314d"},
		{"community", "Komiic", "komiic", "1.1.7", "komiic.cc", "65bb00adc2bd6995fbfafee12ebc70801080bffe04cd55656283c146acab5d45"},
		{"community", "manga_dex", "manga_dex", "1.2.3", "api.mangadex.org", "8d48a7e74c307236e3f72bf97fcc398a52aa3c4c68862a7de04af9b4bb34773f"},
	} {
		t.Run(tc.dir+"/"+tc.key, func(t *testing.T) {
			data, err := os.ReadFile("build/" + tc.dir + "/" + tc.file + ".js")
			if os.IsNotExist(err) && os.Getenv("RELAY_REQUIRE_"+strings.ToUpper(tc.dir)) != "1" {
				t.Skip("see README for pinned originals")
			}
			if err != nil || digest(data) != tc.hash {
				t.Fatal("missing or mismatched fixture", err)
			}
			checkScriptPolling(t, tc.key, tc.version, string(data), tc.host, tc.dir == "community" || tc.key != "baozi")
		})
	}
}

func TestOfflineScriptPolling(t *testing.T) {
	for _, fcm := range []bool{false, true} {
		t.Run(fmt.Sprint(fcm), func(t *testing.T) { checkScriptPolling(t, "demo", "1.0.0", demoJS, "example.com", fcm) })
	}
}

func checkScriptPolling(t *testing.T, key, version, js, host string, fcm bool) {
	project := ""
	if fcm {
		project = "test-123"
	}
	f := newFixture(t, project)
	var pushes, stage, calls atomic.Int32
	verify := func(data map[string]string) {
		if !maps.Equal(data, message(f.secret, "follow_v1", data["eventId"], 1)) {
			t.Error("bad signed push")
		}
		pushes.Add(1)
	}
	f.web = sourceServer(t, func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/token" {
			var data map[string]string
			if json.NewDecoder(r.Body).Decode(&data) != nil {
				t.Error("bad WebPush")
			}
			verify(data)
			w.WriteHeader(201)
			return
		}
		calls.Add(1)
		n := stage.Load()
		if n == 0 {
			w.WriteHeader(503)
			return
		}
		switch key {
		case "demo":
			fmt.Fprintf(w, "<h1>chapter-%d</h1>", n)
		case "baozi":
			fmt.Fprintf(w, `<h1 class="comics-detail__title">Book</h1><div class="l-content"><div><div><amp-img src="cover"></amp-img></div></div></div><h2 class="comics-detail__author">Author</h2><div class="supporting-text"><div><span><em>(2026年12月29日)</em></span></div></div><p class="comics-detail__desc">Story</p><div id="chapter-items"><div class="comics-chapters"><a><div><span>C%d</span></div></a></div></div>`, n)
		case "manga_dex":
			switch {
			case strings.HasSuffix(r.URL.Path, "/feed"):
				id := "z"
				if n == 2 {
					id = "a"
				}
				fmt.Fprintf(w, `{"data":[{"id":%q,"attributes":{"chapter":"1","translatedLanguage":"en","publishedAt":"2026-12-22T00:00:00Z"}}],"total":1}`, id)
			case strings.HasPrefix(r.URL.Path, "/statistics"):
				fmt.Fprint(w, `{"statistics":{}}`)
			default:
				fmt.Fprint(w, `{"data":{"id":"book","attributes":{"title":{"en":"Book"},"altTitles":[],"tags":[]},"relationships":[]}}`)
			}
		case "Komiic":
			if r.Method != "POST" || r.Header.Get("Content-Type") != "application/json" {
				t.Error("bad GraphQL request")
			}
			fmt.Fprintf(w, `{"data":{"recommendComicById":[],"comicByIds":[{"id":"book","title":"Book","authors":[],"categories":[],"dateUpdated":"2026-12-29T12:00:00Z"}],"chaptersByComicId":[{"id":"c%d","serial":"1"}]}}`, n)
		}
	})
	if fcm {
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
			if json.NewDecoder(req.Body).Decode(&env) != nil || env.Message.FID != fid {
				t.Error("invalid FCM")
			}
			verify(env.Message.Data)
			return fcmReply(200, fcmSendOK)
		})
	}
	raw := snapshotRequest(1, installPolicy(t, f, key, version, js, host))
	f.post(t, dynamicPath, raw, 200)
	if !fcm {
		f.post(t, "/v2/push-endpoint", upBody, 200)
	}
	// No client synchronization between initial baseline and delivery.
	poll := func(n int32) *book {
		t.Helper()
		stage.Store(n)
		f.change(t, func(s *state) { s.Dynamic[key].Books["book"].Due = 0 })
		if err := f.poll(t.Context(), 0); err != nil {
			t.Fatal(err)
		}
		return f.read(t).Dynamic[key].Books["book"]
	}
	base := poll(1)
	if base.Checked == 0 || base.Marker == "" || pushes.Load() != 0 {
		t.Fatalf("baseline %+v requests %d", base, calls.Load())
	}
	if failed := poll(0); failed.Marker != base.Marker || failed.Failure == nil {
		t.Fatal("bad response overwrote baseline")
	}
	changed := poll(2)
	if key == "manga_dex" && changed.Marker != "2026-12-22|a|en" {
		t.Fatal(changed.Marker)
	}
	if changed.Changed == 0 || changed.Marker == base.Marker || pushes.Load() != 1 {
		t.Fatal("missing signed delivery", changed, pushes.Load())
	}
	if repeat := poll(2); repeat.Changed != changed.Changed || pushes.Load() != 1 {
		t.Fatal("duplicate push")
	}
	reply := f.post(t, dynamicPath, raw, 200)
	if reply["changes"].(map[string]any)[key].(map[string]any)["book"] != float64(changed.Changed) {
		t.Fatal("no per-book sync")
	}
	prior := calls.Load()
	f.post(t, dynamicPath, snapshotRequest(2, ""), 200)
	if err := f.poll(t.Context(), 0); err != nil || calls.Load() != prior || len(f.read(t).Dynamic) > 0 {
		t.Fatal("continued after revoke")
	}
}
