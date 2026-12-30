package main

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"
)

func (db *store) invite(cert tls.Certificate, host, port string) (result, error) {
	n, err := strconv.ParseUint(port, 10, 16)
	if err != nil || n == 0 || len(host) > 253 {
		return nil, errInvalid
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		if ip.Is4In6() || ip.Zone() != "" {
			return nil, errInvalid
		}
	} else {
		numeric := true
		for _, label := range strings.Split(host, ".") {
			if !pushLabel.MatchString(label) {
				return nil, errInvalid
			}
			numeric = numeric && numericTLD.MatchString(label)
		}
		if numeric {
			return nil, errInvalid
		}
	}
	code := randomHex(32)
	err = db.update(func(s *state) bool {
		s.InviteHash = digest([]byte(code))
		s.Expires = time.Now().Unix() + 300
		return true
	})
	if err != nil {
		return nil, err
	}
	return result{"v": 1, "pin": digest(cert.Certificate[0]), "endpoint": "https://" + net.JoinHostPort(host, strconv.Itoa(int(n))), "code": code}, nil
}

func readConfig(dir, name string) ([]byte, error) {
	f, err := os.Open(filepath.Join(dir, name))
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return readLimit(f, 64<<10)
}

func readSources(dir string) (sourceConfig, error) {
	var cfg sourceConfig
	raw, err := readConfig(dir, "sources.json")
	if errors.Is(err, os.ErrNotExist) {
		return cfg, nil
	}
	if err != nil || parseObject(raw) == nil || json.Unmarshal(raw, &cfg) != nil {
		return cfg, errInvalid
	}
	return cfg, nil
}

func (r *relay) daemon(ctx context.Context, addr string, cert tls.Certificate) error {
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	// Like the single-device Python relay, bound concurrent TLS handshakes too.
	var connections atomic.Int32
	srv := &http.Server{
		ConnState: func(c net.Conn, state http.ConnState) {
			switch state {
			case http.StateNew:
				if connections.Add(1) > 6 {
					c.Close()
				}
			case http.StateClosed, http.StateHijacked:
				connections.Add(-1)
			}
		},
		Handler: r, TLSConfig: &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		ReadTimeout: 8 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 15 * time.Second,
		MaxHeaderBytes: 16 << 10, ErrorLog: log.New(io.Discard, "", 0),
	}
	done := make(chan error, 1)
	go func() { done <- srv.ServeTLS(ln, "", "") }()
	ctx, cancel := context.WithCancel(ctx)
	stopped := make(chan struct{})
	go func() {
		defer close(stopped)
		for ctx.Err() == nil {
			if err := r.poll(ctx, time.Second); err != nil && ctx.Err() == nil {
				log.Print("poll unavailable")
			}
			select {
			case <-ctx.Done():
				return
			case <-r.wake:
			case <-time.After(15 * time.Second):
			}
		}
	}()
	select {
	case <-ctx.Done():
		timeout, stop := context.WithTimeout(context.Background(), 10*time.Second)
		err = srv.Shutdown(timeout)
		stop()
	case err = <-done:
	}
	cancel()
	<-stopped
	return err
}

func run(ctx context.Context, args []string) error {
	if len(args) == 0 || len(args) > 1 && args[0] != "invite" {
		return errInvalid
	}
	dir := os.Getenv("RELAY_DATA")
	if dir == "" {
		dir = "data"
	}
	addr := os.Getenv("RELAY_LISTEN")
	if addr == "" {
		addr = ":8787"
	}
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return err
	}
	switch args[0] {
	case "health":
		if host == "" || host == "0.0.0.0" || host == "::" {
			host = "127.0.0.1"
		}
		conn, err := net.DialTimeout("tcp", net.JoinHostPort(host, port), 2*time.Second)
		if err != nil {
			return err
		}
		return conn.Close()
	case "invite":
		if len(args) != 2 && len(args) != 3 {
			return errInvalid
		}
		if len(args) == 3 {
			port = args[2]
		}
	case "unpair":
		db := &store{dir: dir}
		return db.update(func(s *state) bool { s.unpair(); return true })
	case "daemon", "poll":
	default:
		return errInvalid
	}
	r := &relay{trustedDir: os.Getenv("RELAY_TRUSTED_DIR"), socket: os.Getenv("RELAY_SANDBOX_SOCKET"), web: webPush{PlainHost: os.Getenv("RELAY_PLAIN_HOST")}, wake: make(chan struct{}, 1)}
	project := ""
	configDir := dir
	if d := os.Getenv("RELAY_FCM_DIR"); d != "" {
		r.fcm, err = loadFCM(d)
		if err != nil {
			return err
		}
		project, configDir = r.fcm.Project, d
	}
	db, cert, err := openStore(dir, project)
	if err != nil {
		return err
	}
	r.db = db
	if args[0] == "invite" {
		invitation, err := db.invite(cert, args[1], port)
		if err != nil {
			return err
		}
		return json.NewEncoder(os.Stdout).Encode(invitation)
	}
	cfg, err := readSources(configDir)
	if err != nil {
		return err
	}
	r.fetch = cfg.fetch
	worker, err := db.lock("worker.lock", syscall.LOCK_NB)
	if err != nil {
		return err
	}
	defer worker.Close()
	if args[0] == "poll" {
		return r.poll(ctx, time.Second)
	}
	return r.daemon(ctx, addr, cert)
}

func main() {
	syscall.Umask(0077)
	if len(os.Args) == 2 && os.Args[1] == "--sandbox" {
		os.Exit(sandboxMain())
	}
	if len(os.Args) == 2 && os.Args[1] == "--sandbox-server" {
		if serveSandbox(os.Getenv("RELAY_SANDBOX_SOCKET")) != nil {
			os.Exit(1)
		}
		return
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	if err := run(ctx, os.Args[1:]); err != nil && !errors.Is(err, context.Canceled) {
		fmt.Fprintln(os.Stderr, "relay: command failed; check configuration, state directory, address and worker lock")
		fmt.Fprintln(os.Stderr, "usage: relay daemon | invite HOST [PORT] | health | poll | unpair")
		os.Exit(1)
	}
}
