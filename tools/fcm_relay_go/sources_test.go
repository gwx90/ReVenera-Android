package main

import (
	"bytes"
	"compress/gzip"
	"crypto/aes"
	"crypto/md5"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"strings"
	"testing"
)

type sourceMock func(*http.Request) *http.Response

func (m sourceMock) RoundTrip(r *http.Request) (*http.Response, error) { return m(r), nil }

func sourceFixture(t *testing.T, mock sourceMock) sourceConfig {
	t.Helper()
	var cfg sourceConfig
	if err := json.Unmarshal([]byte(`{"api":"Test","signature":"key","copy_manga":{"signature":"Zml4dHVyZQ==","umstring":"fixture"},"jm":{"auth":"test-auth","data":"test-data","version":"1.2.3"}}`), &cfg); err != nil {
		t.Fatal(err)
	}
	old := sourceClient.Transport
	if old.(*http.Transport).Proxy != nil || sourceClient.Timeout <= 0 {
		t.Fatal("source client must be direct and bounded")
	}
	sourceClient.Transport = mock
	t.Cleanup(func() { sourceClient.Transport = old })
	return cfg
}

func sourceReply(status int, body string) *http.Response {
	return &http.Response{StatusCode: status, Header: http.Header{}, Body: io.NopCloser(strings.NewReader(body)), ContentLength: int64(len(body))}
}

func checkSource(t *testing.T, cfg sourceConfig, source, id, token string, want int64, status int) {
	t.Helper()
	if rev, code := cfg.fetch(t.Context(), source, id, token); rev != want || code != status {
		t.Fatalf("%s got (%d,%d), want (%d,%d)", source, rev, code, want, status)
	}
}

const (
	fixtureTime   = 1704067200000
	fixtureLink   = `<a href="/comic/Ab-_1/extra">Fixture</a>`
	fixturePublic = fixtureLink + `<span>最後更新：</span><b>2024-01-01</b>`
	fixtureDetail = `{"code":200,"results":{"comic":{"path_word":"Ab-_1","datetime_updated":"2024-01-01 08:00:00"}}}`
)

func TestSourcePica(t *testing.T) {
	const id = "aaaaaaaaaaaaaaaaaaaaaaaa"
	const token = "demo-token-for-test"
	const detail = `{"data":{"comic":{"_id":"` + id + `","updated_at":"2024-01-01T00:00:00.123Z"}}}`
	body, status := detail, 200
	cfg := sourceFixture(t, func(r *http.Request) *http.Response {
		h := r.Header.Get
		material := "comics/" + id + h("time") + h("nonce") + "gettest"
		if r.Method != "GET" || r.URL.String() != "https://picaapi.picacomic.com/comics/"+id || h("Authorization") != token || h("api-key") != "Test" || len(h("nonce")) != 32 || h("signature") != fmt.Sprintf("%x", mac([]byte("key"), []byte(material))) {
			t.Fatal("invalid Pica request")
		}
		res := sourceReply(status, body)
		res.Header.Set("Location", "https://invalid.example/")
		return res
	})
	checkSource(t, cfg, "picacg", id, token, fixtureTime+123, 200)
	for _, body = range []string{strings.Replace(detail, id, "other", 1), strings.Replace(detail, ".123Z", "", 1), detail + strings.Repeat(" ", 1<<19), "{", detail + "\xff"} {
		checkSource(t, cfg, "picacg", id, token, 0, 0)
	}
	for _, status = range []int{210, 302, 401, 403, 429, 503} {
		checkSource(t, cfg, "picacg", id, token, 0, status)
	}
}

func TestSourceCopy(t *testing.T) {
	page, status, detail := fixturePublic, 200, fixtureDetail
	calls := 0
	pseudo := ""
	cfg := sourceFixture(t, func(r *http.Request) *http.Response {
		h := r.Header.Get
		switch r.URL.String() {
		case "https://www.copy20.com/comic/Ab-_1":
			if h("Authorization") != "" || h("umstring") != "" || h("User-Agent") != "Mozilla/5.0" {
				t.Fatal("non-public request")
			}
			return sourceReply(status, page)
		case "https://api.copy2000.online/api/v3/comic2/Ab-_1?in_mainland=false&platform=3":
			calls++
			if h("Authorization") != "Token fixture" || h("x-auth-signature") != fmt.Sprintf("%x", mac([]byte("fixture"), []byte(h("x-auth-timestamp")))) || !regexp.MustCompile(`^[A-Z]{2}\d[A-Z]\.\d{6}\.\d{3}$`).MatchString(h("device")) || len(h("pseudoid")) != 16 || pseudo != "" && pseudo != h("pseudoid") {
				t.Fatal("invalid Copy request")
			}
			pseudo = h("pseudoid")
			return sourceReply(200, detail)
		default:
			t.Fatal("unexpected route")
			return nil
		}
	})
	check := func(rev int64, code int) {
		t.Helper()
		checkSource(t, cfg, "copy_manga", "Ab-_1", "fixture", rev, code)
	}
	checkSource(t, sourceConfig{}, "copy_manga", "Ab-_1", "fixture", fixtureTime-28800000, 200)
	for _, page = range []string{"", "<html>login</html>", strings.Replace(fixturePublic, "Ab-_1", "Ab-_12", 1), strings.Replace(fixturePublic, "01-01", "02-31", 1), fixturePublic[:len(fixturePublic)-12], "<!--" + fixturePublic + "-->", "<script>" + fixturePublic + "</script>", fixtureLink + "Access denied. Login required"} {
		check(0, 0)
	}
	if calls != 0 {
		t.Fatal("unexpected authenticated fallback")
	}
	status = 401
	check(fixtureTime, 200)
	status = 200
	for _, page = range []string{"請先登入", fixtureLink + "<span>最後更新：</span>", fixtureLink} {
		check(fixtureTime, 200)
	}
	for _, code := range []int{401, 429} {
		detail = fmt.Sprintf(`{"code":%d}`, code)
		check(0, code)
	}
	for _, detail = range []string{"{}", "[]", "bad", strings.Replace(fixtureDetail, "Ab-_1", "other", 1), strings.Replace(fixtureDetail, "200", "null", 1)} {
		check(0, 0)
	}
	detail = fixtureDetail
	cfg.CopyManga.UMString = strings.Repeat("a", 4096)
	check(fixtureTime, 200)
	before := calls
	cfg.CopyManga.UMString += "a"
	check(0, 0)
	cfg.CopyManga.UMString = "bad\n"
	check(0, 0)
	if calls != before {
		t.Fatal("invalid umstring sent")
	}
}

func TestSourceHTML(t *testing.T) {
	const title = `<h3 class="extra col-md-12">Fixture</h3>`
	const date = `<p><b>更新时间：</b>&nbsp;2024-01-01 08:00:00</p>`
	const gallery = `<script>var gid = 42; var token = "0123456789";</script><div id="gdd"><a href="/g/97/aaaaabbbbb/">Parent</a></div><p><a href="/g/98/aaaaabbbbb/">Comments</a></p>`
	const updated = `<div id="gnd"><div><a href="https://e-hentai.org/g/55/aa12345678/">a</a></div><br><a href="/g/53/ab00000000/">b</a></div>`
	url := "https://www.yamibo.com/manga/123"
	var page string
	cfg := sourceFixture(t, func(r *http.Request) *http.Response {
		if r.URL.String() != url || r.Header.Get("Authorization") != "" {
			t.Fatal("unexpected detail request")
		}
		return sourceReply(200, page)
	})
	page = `<link rel="canonical" href="/manga/123">` + title + date
	checkSource(t, cfg, "baihehui", "123", "", fixtureTime, 200)
	page = title + "<p>更新时间：：2024-01-01T09:00:00+09:00</p>"
	checkSource(t, cfg, "baihehui", "123", "", fixtureTime, 200)
	for _, page = range []string{date, title, title + date + date, title + title + date, title + "<script>" + date + "</script>", title + date + `<link rel="canonical" href="/manga/456">`, title + strings.Replace(date, "2024", "2999", 1)} {
		checkSource(t, cfg, "baihehui", "123", "", 0, 0)
	}
	const id = "42/0123456789"
	url = "https://e-hentai.org/g/" + id + "/"
	page = gallery
	checkSource(t, cfg, "ehentai", id, "", 42, 200)
	page += updated
	checkSource(t, cfg, "ehentai", id, "", 55, 200)
	for _, page = range []string{"login", strings.Replace(gallery, "gdd", "404", 1), strings.Replace(gallery, "42;", "41;", 1), strings.Replace(gallery, "0123456789", "1234567890", 1), gallery + updated[:len(updated)-6], gallery + `<div id="gnd"><a href="https://invalid.example/g/100/abcdefabcd/"></a></div>`} {
		checkSource(t, cfg, "ehentai", id, "", 0, 0)
	}
}

func TestSourceJM(t *testing.T) {
	const album = `{"id":"42","series":[{"id":51},{"id":"42"}],"total_photos":20,"addtime":"1704067200"}`
	body := ""
	cfg := sourceFixture(t, func(r *http.Request) *http.Response {
		stamp, v, _ := strings.Cut(r.Header.Get("tokenparam"), ",")
		if r.URL.String() != "https://www.cdnhjk.net/album?id=42" || v != "1.2.3" || r.Header.Get("token") != fmt.Sprintf("%x", md5.Sum([]byte(stamp+"test-auth"))) || r.Header.Get("Authorization") != "" || r.Header.Get("Cookie") != "" {
			t.Fatal("invalid guest request")
		}
		if body != "" {
			return sourceReply(200, body)
		}
		block, _ := aes.NewCipher([]byte(fmt.Sprintf("%x", md5.Sum([]byte(stamp+"test-data")))))
		n := 16 - len(album)%16
		data := append([]byte(album), bytes.Repeat([]byte{byte(n)}, n)...)
		for i := 0; i < len(data); i += 16 {
			block.Encrypt(data[i:], data[i:])
		}
		return sourceReply(200, `{"data":"`+base64.StdEncoding.EncodeToString(data)+`"}`)
	})
	checkSource(t, cfg, "jm", "42", "", 51000020, 200)
	for _, body = range []string{"{}", "bad", `{"data":"aGVsbG8="}`, `{"data":"invalid!"}`} {
		checkSource(t, cfg, "jm", "42", "", 0, 0)
	}
	for data, want := range map[string]int64{
		`{"id":42,"series":[],"total_photos":"22"}`:  42000022,
		strings.Replace(album, "51", "62", 1):        62000020,
		strings.Replace(album, "51", "0", 1):         0,
		strings.Replace(album, "42", "41", 1):        0,
		strings.Replace(album, ":20", ":1000000", 1): 0,
		`{"id":42,"series":null,"total_photos":20}`:  0,
	} {
		if got, _ := albumRevision([]byte(data), "42"); got != want {
			t.Fatalf("album got %d want %d", got, want)
		}
	}
}

func TestSourceBounds(t *testing.T) {
	compress := func(s string) string {
		var b bytes.Buffer
		z := gzip.NewWriter(&b)
		io.WriteString(z, s)
		z.Close()
		return b.String()
	}
	compressed := compress(fixturePublic)
	body := compressed
	encoding := "gzip"
	var delta int64
	cfg := sourceFixture(t, func(r *http.Request) *http.Response {
		res := sourceReply(200, body)
		res.Header.Set("Content-Encoding", encoding)
		res.ContentLength += delta
		return res
	})
	checkSource(t, cfg, "copy_manga", "Ab-_1", "", fixtureTime-28800000, 200)
	for _, body = range []string{"bad", compressed[:len(compressed)-1], compressed + compressed, compress(fixturePublic + strings.Repeat(" ", 1<<20)), compressed + strings.Repeat(" ", 1<<20)} {
		checkSource(t, cfg, "copy_manga", "Ab-_1", "", 0, 0)
	}
	body = fixturePublic
	encoding = "br"
	checkSource(t, cfg, "copy_manga", "Ab-_1", "", 0, 0)
	encoding = "identity"
	delta = 1
	checkSource(t, cfg, "copy_manga", "Ab-_1", "", 0, 0)
}

func TestSourceRejectBeforeRequest(t *testing.T) {
	cfg := sourceFixture(t, func(*http.Request) *http.Response { t.Fatal("unexpected request"); return nil })
	for _, v := range [][3]string{{"jm", "001", ""}, {"jm", "42", "session"}, {"ehentai", "42/0123456789", "session"}, {"baihehui", "１２", ""}, {"copy_manga", "a/b", ""}, {"copy_manga", "abc", "fixture\r\nx: bad"}, {"picacg", "aaaaaaaaaaaaaaaaaaaaaaaa", "short"}, {"unknown", "1", ""}} {
		checkSource(t, cfg, v[0], v[1], v[2], 0, 0)
	}
}
