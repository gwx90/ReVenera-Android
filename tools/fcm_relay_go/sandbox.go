package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"os"
	"os/exec"
	"time"
)

const (
	checkTimeout = 15 * time.Second
	inputLimit   = 7 << 20 // worst-case JSON escaping of a 1 MiB script
	requestLimit = 256 << 10
	replyLimit   = 6 << 20 // base64 for a bounded, decoded response
)

type scriptInput struct{ Key, Version, ID, Code string }

func writeFrame(w io.Writer, data any, limit int) error {
	b, err := json.Marshal(data)
	if err != nil || len(b) > limit {
		return errInvalid
	}
	if err = binary.Write(w, binary.BigEndian, uint32(len(b))); err != nil {
		return err
	}
	_, err = w.Write(b)
	return err
}

func readFrame(r io.Reader, data any, limit int) error {
	var n uint32
	if binary.Read(r, binary.BigEndian, &n) != nil || n == 0 || n > uint32(limit) {
		return errInvalid
	}
	b := make([]byte, n)
	if _, err := io.ReadFull(r, b); err != nil {
		return err
	}
	return json.Unmarshal(b, data)
}

func childCommand(ctx context.Context) (*exec.Cmd, error) {
	exe, err := os.Executable()
	if err != nil {
		return nil, err
	}
	cmd := exec.CommandContext(ctx, exe, "--sandbox")
	cmd.Env = []string{}
	cmd.Dir = "/"
	return cmd, nil
}

// The optional socket belongs to a separate, networkless container. Never
// fall back to local execution if that isolation boundary is unavailable.
func (r *relay) runScript(ctx context.Context, in scriptInput, hosts []string, src *source) (string, int) {
	ctx, cancel := context.WithTimeout(ctx, checkTimeout)
	defer cancel()
	if r.socket != "" {
		c, err := new(net.Dialer).DialContext(ctx, "unix", r.socket)
		if err != nil {
			return "", 0
		}
		defer c.Close()
		stop := context.AfterFunc(ctx, func() { c.Close() })
		defer stop()
		return r.broker(ctx, c, c, in, hosts, src)
	}
	cmd, err := childCommand(ctx)
	if err != nil {
		return "", 0
	}
	w, err := cmd.StdinPipe()
	if err != nil {
		return "", 0
	}
	defer w.Close()
	rd, err := cmd.StdoutPipe()
	if err != nil {
		return "", 0
	}
	defer rd.Close()
	if cmd.Start() != nil {
		return "", 0
	}
	defer func() { cancel(); cmd.Wait() }()
	return r.broker(ctx, rd, w, in, hosts, src)
}

func (r *relay) broker(ctx context.Context, rd io.Reader, w io.Writer, in scriptInput, hosts []string, src *source) (string, int) {
	if writeFrame(w, in, inputLimit) != nil {
		return "", 0
	}
	remaining := int64(checkLimit)
	for i := 0; i <= maxRequests; i++ {
		var q requestFrame
		if readFrame(rd, &q, requestLimit) != nil || ctx.Err() != nil {
			return "", 0
		}
		if q.Marker != "" {
			if len(q.Marker) > 512 || q.URL != "" {
				return "", 0
			}
			return q.Marker, 200
		}
		if i == maxRequests {
			return "", 0
		}
		reply, err := r.web.upstream(ctx, q, hosts, src, &remaining)
		if err != nil {
			return "", 0
		}
		if reply.Status == 401 && reply.authorized || reply.Status == 429 {
			return "", reply.Status
		}
		if writeFrame(w, reply, replyLimit) != nil {
			return "", 0
		}
	}
	return "", 0
}

func serveSandbox(path string) error {
	if path == "" {
		return errInvalid
	}
	if info, err := os.Lstat(path); err == nil && info.Mode()&os.ModeSocket != 0 {
		if err := os.Remove(path); err != nil {
			return err
		}
	}
	ln, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil {
		return err
	}
	defer ln.Close()
	for {
		c, err := ln.AcceptUnix()
		if err != nil {
			return err
		}
		// Passing a duplicate socket FD avoids unbounded pipe-copy goroutines.
		f, err := c.File()
		c.Close()
		if err != nil {
			continue
		}
		ctx, stop := context.WithTimeout(context.Background(), checkTimeout)
		if cmd, err := childCommand(ctx); err == nil {
			cmd.Stdin, cmd.Stdout = f, f
			_ = cmd.Run()
		}
		stop()
		f.Close()
	}
}
