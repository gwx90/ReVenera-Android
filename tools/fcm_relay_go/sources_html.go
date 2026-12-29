package main

import (
	"html"
	"regexp"
	"slices"
	"strconv"
	"strings"
)

var (
	copyHidden = regexp.MustCompile(`(?is)<!--.*?(?:-->|$)|<script\b.*?(?:</script\s*>|$)|<style\b.*?(?:</style\s*>|$)`)
	copyDenied = regexp.MustCompile(`(?i)access denied|forbidden|too many requests|拒絕訪問|拒绝访问|無權訪問|无权访问|禁止訪問|禁止访问`)
	copyLogin  = regexp.MustCompile(`(?i)請先登入|請先登錄|请先登录|login required`)
	copyLink   = regexp.MustCompile(`<(?:a|link)\b[^<>]*\shref\s*=\s*(?:"/comic/([\w-]+)(?:[/?#][^"'<>]*)?"|'/comic/([\w-]+)(?:[/?#][^"'<>]*)?')[^<>]*>`)
	copyDate   = regexp.MustCompile(`最後更新\s*[：:]\s*(?:</?\w[^<>]*>\s*){0,6}([0-9]{4}-[0-9]{2}-[0-9]{2}(?:[^0-9]|$)|[0-9])`)
)

// Only a login prompt or a matching detail page missing its date permits fallback.
func copyPublic(page, id string) (date string, fallback bool) {
	page = copyHidden.ReplaceAllString(page, " ")
	if copyDenied.MatchString(page) {
		return "", false
	}
	login := copyLogin.MatchString(page)
	for _, link := range copyLink.FindAllStringSubmatch(page, -1) {
		if link[1]+link[2] != id {
			continue
		}
		malformed := false
		for _, m := range copyDate.FindAllStringSubmatch(page, -1) {
			if len(m[1]) >= 10 {
				return m[1][:10], false
			}
			malformed = true
		}
		return "", login || !malformed
	}
	return "", login
}

var (
	detailTag    = regexp.MustCompile(`(?is)<!--.*?(?:-->|$)|<(/?)([a-z][\w:-]*)\b((?:"[^"]*"|'[^']*'|[^'"<>])*)>`)
	detailAttr   = regexp.MustCompile(`([^\s=/>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?`)
	scriptEnd    = regexp.MustCompile(`(?i)</script\s*>`)
	styleEnd     = regexp.MustCompile(`(?i)</style\s*>`)
	detailDate   = regexp.MustCompile(`^更新时间[\s\p{Zs}]*[：:]{1,2}[\s\p{Zs}]*(.+)$`)
	galleryID    = regexp.MustCompile(`\bvar\s+gid\s*=\s*([0-9]+)\s*;`)
	galleryToken = regexp.MustCompile(`\bvar\s+token\s*=\s*['"]([0-9a-f]{10})['"]\s*;`)
	galleryLink  = regexp.MustCompile(`^(?:https://e-hentai\.org)?/g/([1-9][0-9]{0,11})/[0-9a-f]{10}/?$`)
)

func detailAttrs(s string) map[string]string {
	attrs := make(map[string]string)
	for _, m := range detailAttr.FindAllStringSubmatch(s, -1) {
		attrs[strings.ToLower(m[1])] = html.UnescapeString(m[2] + m[3] + m[4])
	}
	return attrs
}

// Scan only the detail fields. Script and style bodies never contribute tags.
func htmlRevision(page, source, id string) (int64, int) {
	gallery := source == "ehentai"
	gid, token, _ := strings.Cut(id, "/")
	original, _ := strconv.ParseInt(gid, 10, 64)
	latest := original
	var identified, details, newer, title bool
	var depth int
	var capture, updated string
	var text strings.Builder
	for {
		loc := detailTag.FindStringSubmatchIndex(page)
		if loc == nil {
			break
		}
		if capture != "" {
			text.WriteString(html.UnescapeString(page[:loc[0]]))
		}
		if loc[2] < 0 { // comment
			page = page[loc[1]:]
			continue
		}
		name := strings.ToLower(page[loc[4]:loc[5]])
		attrText := page[loc[6]:loc[7]]
		page = page[loc[1]:]

		if loc[3] > loc[2] {
			if name == "div" && depth > 0 {
				depth--
			}
			if name == capture {
				value := strings.TrimSpace(text.String())
				capture = ""
				if name == "h3" {
					if title || value == "" {
						return 0, 0
					}
					title = true
				} else if m := detailDate.FindStringSubmatch(value); m != nil {
					if updated != "" {
						return 0, 0
					}
					updated = strings.TrimSpace(m[1])
				}
			}
			continue
		}
		if name == "script" || name == "style" {
			end := scriptEnd
			if name == "style" {
				end = styleEnd
			}
			pos := end.FindStringIndex(page)
			if pos == nil {
				break
			}
			if gallery && name == "script" {
				a, b := galleryID.FindStringSubmatch(page[:pos[0]]), galleryToken.FindStringSubmatch(page[:pos[0]])
				if a != nil && b != nil && a[1] == gid && b[1] == token {
					identified = true
				}
			}
			page = page[pos[1]:]
			continue
		}
		attrs := detailAttrs(attrText)
		if gallery {
			if name == "div" {
				if attrs["id"] == "gdd" {
					details = true
				}
				if depth > 0 {
					depth++
				} else if attrs["id"] == "gnd" {
					newer = true
					depth = 1
				}
			} else if name == "a" && depth > 0 {
				if m := galleryLink.FindStringSubmatch(attrs["href"]); m != nil {
					n, _ := strconv.ParseInt(m[1], 10, 64)
					latest = max(latest, n)
				}
			}
			continue
		}
		if name == "link" {
			for _, rel := range strings.Fields(attrs["rel"]) {
				if strings.EqualFold(rel, "canonical") && strings.TrimSuffix(strings.TrimPrefix(attrs["href"], "https://www.yamibo.com"), "/") != "/manga/"+id {
					return 0, 0
				}
			}
		}
		if name == "p" || name == "h3" && slices.Contains(strings.Fields(attrs["class"]), "col-md-12") {
			capture = name
			text.Reset()
		}
	}
	if gallery && identified && details && depth == 0 && (!newer || latest > original) {
		return latest, 200
	}
	if title {
		return sourceVersion(updated, false)
	}
	return 0, 0
}
