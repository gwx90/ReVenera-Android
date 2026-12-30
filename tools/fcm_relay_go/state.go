package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"io"
	"math/big"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"syscall"
	"time"
)

var errInvalid = errors.New("invalid data")

func readLimit(r io.Reader, n int64) ([]byte, error) {
	b, err := io.ReadAll(io.LimitReader(r, n+1))
	if int64(len(b)) > n {
		return nil, errInvalid
	}
	return b, err
}

func noRedirect(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
func randomHex(n int) string {
	buf := make([]byte, n)
	rand.Read(buf)
	return hex.EncodeToString(buf)
}
func mac(key, data []byte) []byte {
	h := hmac.New(sha256.New, key)
	h.Write(data)
	return h.Sum(nil)
}
func digest(b []byte) string { h := sha256.Sum256(b); return hex.EncodeToString(h[:]) }

type book struct {
	Marker  string `json:",omitempty"`
	Job     uint64
	Version int64
	Due     int64
	Checked int64
	Changed int64
	Failure *int
	Pending string
}
type source struct {
	RateLimitedUntil int64     `json:",omitempty"`
	Script           scriptRef `json:",omitzero"`
	Cookie           string    `json:",omitempty"`
	Token            string
	Expired          bool
	Books            map[string]*book
}
type event struct {
	Session string // Source for login alerts. Update counts come from surviving books.
	Retry   int64
}
type state struct {
	Dynamic               map[string]*source   `json:",omitempty"`
	PendingTrust          map[string]scriptRef `json:",omitempty"`
	DynamicRevision       int64                `json:",omitempty"`
	DynamicHash           string               `json:",omitempty"`
	Project, Secret       string
	VAPID                 string `json:",omitempty"`
	InviteHash            string
	Expires               int64
	Registration          string
	Endpoint              endpoint
	Synced, Sent, Preview int64
	NextJob               uint64
	Sources               map[string]*source
	Outbox                map[string]event
}

func (s *state) clearDevice() {
	s.Dynamic = nil
	s.PendingTrust = nil
	s.DynamicHash = "" // Keep the revision as a tombstone until the secret rotates.
	s.Registration = ""
	s.Endpoint = endpoint{}
	s.Synced, s.Sent, s.Preview = 0, 0, 0
	s.Sources = make(map[string]*source)
	s.Outbox = make(map[string]event)
}
func (s *state) unpair() {
	s.clearDevice()
	s.InviteHash, s.Expires = "", 0
	s.DynamicRevision = 0
	s.Secret = randomHex(32)
}

type store struct {
	vapid *ecdsa.PrivateKey
	dir   string
	mu    sync.Mutex
}

// Lock a stable sibling, never the inode replaced by rename. A CLI transaction
// and the next daemon transaction see the same state even across processes.
func (db *store) lock(name string, flags int) (*os.File, error) {
	f, err := os.OpenFile(filepath.Join(db.dir, name), os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	if err = syscall.Flock(int(f.Fd()), syscall.LOCK_EX|flags); err != nil {
		f.Close()
		return nil, err
	}
	return f, nil
}

func (db *store) write(name string, b []byte) error {
	f, err := os.CreateTemp(db.dir, ".new-")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	if _, err = f.Write(b); err == nil {
		err = f.Sync()
	}
	if closeErr := f.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	if err = os.Rename(f.Name(), filepath.Join(db.dir, name)); err != nil {
		return err
	}
	d, err := os.Open(db.dir)
	if err != nil {
		return err
	}
	defer d.Close()
	return d.Sync()
}

func (db *store) transaction(initProject *string, fn func(*state, bool) bool) error {
	db.mu.Lock()
	defer db.mu.Unlock()
	f, err := db.lock("state.lock", 0)
	if err != nil {
		return err
	}
	defer f.Close()
	var s state
	b, err := os.ReadFile(filepath.Join(db.dir, "state.json"))
	fresh := errors.Is(err, os.ErrNotExist) && initProject != nil
	if fresh {
		s.Project = *initProject
		s.unpair()
	} else if err != nil {
		return err
	} else if json.Unmarshal(b, &s) != nil || !hex64.MatchString(s.Secret) || s.Sources == nil || s.Outbox == nil || (initProject != nil && s.Project != *initProject) {
		return errInvalid
	}
	if !fn(&s, fresh) {
		return nil
	}
	b, err = json.Marshal(&s)
	if err != nil {
		return err
	}
	return db.write("state.json", b)
}

func (db *store) update(fn func(*state) bool) error {
	return db.transaction(nil, func(s *state, _ bool) bool { return fn(s) })
}
func (db *store) snapshot() (*state, error) {
	var s *state
	err := db.update(func(current *state) bool { s = current; return false })
	return s, err
}

func openStore(dir, project string) (*store, tls.Certificate, error) {
	var cert tls.Certificate
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, cert, err
	}
	db := &store{dir: dir}
	var keyErr error
	err := db.transaction(&project, func(s *state, fresh bool) bool {
		cert, keyErr = db.identity(fresh)
		upgrade := project == "" && s.VAPID == ""
		if keyErr == nil && project == "" {
			keyErr = db.loadVAPID(s)
		}
		return (fresh || upgrade) && keyErr == nil
	})
	if err == nil {
		err = keyErr
	}
	return db, cert, err
}

func (db *store) identity(fresh bool) (tls.Certificate, error) {
	const file = "identity.pem"
	data, err := os.ReadFile(filepath.Join(db.dir, file))
	// Never change the pin of an existing device after a partial restore.
	if fresh && errors.Is(err, os.ErrNotExist) {
		key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return tls.Certificate{}, err
		}
		now := time.Now()
		tmpl := &x509.Certificate{
			SerialNumber: big.NewInt(now.UnixNano()), Subject: pkix.Name{CommonName: "ReVenera"},
			NotBefore: now.Add(-time.Minute), NotAfter: now.AddDate(10, 0, 0),
			KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		}
		raw, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
		if err != nil {
			return tls.Certificate{}, err
		}
		priv, err := x509.MarshalECPrivateKey(key)
		if err != nil {
			return tls.Certificate{}, err
		}
		data = append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: raw}), pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: priv})...)
		if err = db.write(file, data); err != nil {
			return tls.Certificate{}, err
		}
	} else if err != nil {
		return tls.Certificate{}, err
	}
	return tls.X509KeyPair(data, data)
}
