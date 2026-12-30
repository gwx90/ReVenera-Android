package main

import (
	_ "embed"
	"encoding/json"
	"os"
	"regexp"
	"runtime/debug"
	"strings"
	"syscall"
	"time"

	"github.com/PuerkitoBio/goquery"
	"github.com/dop251/goja"
	"github.com/dop251/goja/parser"
)

//go:embed checker.js
var checkerJS string
var sourceClass = regexp.MustCompile(`(?m)^\s*class\s+([A-Za-z_$][A-Za-z0-9_$]*)\s+extends\s+ComicSource\s*\{`)

// No node modules, UI bridge, source maps, filesystem, process or socket APIs.
// Interrupt cannot stop native Go code. The parent owns the hard deadline.
func sandboxMain() int {
	if syscall.Setrlimit(syscall.RLIMIT_CPU, &syscall.Rlimit{Cur: 3, Max: 3}) != nil {
		return 1
	}
	debug.SetMemoryLimit(80 << 20) // Soft GC target only. Compose limits the sandbox service to 128 MiB.
	var in scriptInput
	if readFrame(os.Stdin, &in, inputLimit) != nil {
		return 1
	}
	match := sourceClass.FindStringSubmatch(in.Code)
	if match == nil {
		return 1
	}
	vm := goja.New()
	vm.SetParserOptions(parser.WithDisableSourceMaps)
	vm.SetMaxCallStackSize(256)
	timer := time.AfterFunc(checkTimeout, func() { vm.Interrupt("deadline") })
	defer timer.Stop()
	vm.Set("bridgeRequest", func(raw string) string {
		var q requestFrame
		var reply responseFrame
		if len(raw) > requestLimit || json.Unmarshal([]byte(raw), &q) != nil || q.Marker != "" ||
			writeFrame(os.Stdout, q, requestLimit) != nil || readFrame(os.Stdin, &reply, replyLimit) != nil {
			panic(vm.NewTypeError("request failed"))
		}
		data, _ := json.Marshal(struct {
			Status int    `json:"status"`
			Body   string `json:"body"`
		}{reply.Status, string(reply.Body)})
		return string(data)
	})
	bindDOM(vm)
	if _, err := vm.RunString(checkerJS); err != nil {
		return 1
	}
	if _, err := vm.RunString(in.Code + "\n;globalThis.__source = new " + match[1] + "()"); err != nil {
		return 1
	}
	check, ok := goja.AssertFunction(vm.Get("checkSource"))
	if !ok {
		return 1
	}
	value, err := check(goja.Undefined(), vm.ToValue(in.Key), vm.ToValue(in.Version), vm.ToValue(in.ID))
	if err != nil {
		return 1
	}
	promise, ok := value.Export().(*goja.Promise)
	if !ok || promise.State() != goja.PromiseStateFulfilled {
		return 1
	}
	marker, ok := promise.Result().Export().(string)
	if !ok || marker == "" || len(marker) > 512 || writeFrame(os.Stdout, requestFrame{Marker: marker}, requestLimit) != nil {
		return 1
	}
	return 0
}

// Keep Go objects private. JavaScript receives only opaque indices and text.
func bindDOM(vm *goja.Runtime) {
	var nodes []*goquery.Selection
	add := func(n *goquery.Selection) int {
		if len(nodes) >= 20000 {
			panic(vm.NewTypeError("node limit"))
		}
		nodes = append(nodes, n)
		return len(nodes) - 1
	}
	node := func(i int) *goquery.Selection {
		if i < 0 || i >= len(nodes) {
			panic(vm.NewTypeError("unknown node"))
		}
		return nodes[i]
	}
	vm.Set("parseHTML", func(body string) int {
		if len(body) > responseLimit {
			panic(vm.NewTypeError("document limit"))
		}
		doc, err := goquery.NewDocumentFromReader(strings.NewReader(body))
		if err != nil {
			panic(vm.NewTypeError("invalid html"))
		}
		return add(doc.Selection)
	})
	vm.Set("selectHTML", func(i int, query string, first bool) string {
		if len(query) > 512 {
			panic(vm.NewTypeError("selector limit"))
		}
		found := node(i).Find(query)
		if first {
			found = found.First()
		}
		ids := []int{}
		found.Each(func(_ int, n *goquery.Selection) { ids = append(ids, add(n)) })
		b, _ := json.Marshal(ids)
		return string(b)
	})
	vm.Set("nodeText", func(i int) string { return node(i).Text() })
	vm.Set("attributes", func(i int) string {
		attrs := map[string]string{}
		for _, a := range node(i).Nodes[0].Attr {
			attrs[a.Key] = a.Val
		}
		b, _ := json.Marshal(attrs)
		return string(b)
	})
}
