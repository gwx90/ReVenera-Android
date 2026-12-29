package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

// The state lock also serializes upgrades of pre-VAPID poll directories.
// A missing key after registration must not silently invalidate subscriptions.
func (db *store) loadVAPID(s *state) error {
	const name = "vapid.der"
	der, err := readConfig(db.dir, name)
	if errors.Is(err, os.ErrNotExist) && s.VAPID == "" {
		key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return err
		}
		der, err = x509.MarshalECPrivateKey(key)
		if err != nil {
			return err
		}
		if err = db.write(name, der); err != nil {
			return err
		}
	} else if err != nil {
		return err
	}
	key, err := x509.ParseECPrivateKey(der)
	if err != nil || key.Curve != elliptic.P256() {
		return errInvalid
	}
	public, err := key.PublicKey.ECDH()
	if err != nil {
		return err
	}
	encoded := base64.RawURLEncoding.EncodeToString(public.Bytes())
	if s.VAPID != "" && s.VAPID != encoded {
		return errInvalid
	}
	db.vapid, s.VAPID = key, encoded
	return nil
}

func vapidAuthorization(key *ecdsa.PrivateKey, target *url.URL, now time.Time) (string, error) {
	if key == nil {
		return "", errInvalid
	}
	host := strings.ToLower(target.Hostname())
	if strings.Contains(host, ":") {
		host = "[" + host + "]"
	}
	if port := target.Port(); port != "" {
		n, err := strconv.Atoi(port)
		if err != nil {
			return "", errInvalid
		}
		if n != 443 {
			host += ":" + strconv.Itoa(n)
		}
	}
	claims, err := json.Marshal(result{
		"aud": "https://" + host,
		"exp": now.Add(10 * time.Minute).Unix(),
		"sub": "https://github.com/gwx90/ReVenera-Android/issues",
	})
	if err != nil {
		return "", err
	}
	encode := base64.RawURLEncoding.EncodeToString
	input := encode([]byte(`{"typ":"JWT","alg":"ES256"}`)) + "." + encode(claims)
	hash := sha256.Sum256([]byte(input))
	r, s, err := ecdsa.Sign(rand.Reader, key, hash[:])
	if err != nil {
		return "", err
	}
	// JOSE ES256 uses two fixed-width unsigned integers, not a DER sequence.
	var sig [64]byte
	r.FillBytes(sig[:32])
	s.FillBytes(sig[32:])
	public, err := key.PublicKey.ECDH()
	if err != nil {
		return "", err
	}
	return "vapid t=" + input + "." + encode(sig[:]) + ", k=" + encode(public.Bytes()), nil
}
