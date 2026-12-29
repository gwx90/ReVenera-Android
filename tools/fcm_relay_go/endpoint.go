package main

import (
	"context"
	"crypto/x509"
	"errors"
	"net"
	"net/netip"
	"net/url"
	"regexp"
	"strconv"
	"strings"
)

type endpoint struct {
	URL    string `json:"url"`
	P256dh string `json:"p256dh,omitempty"`
	Auth   string `json:"auth,omitempty"`
}

type webPush struct {
	PlainHost string
	lookup    func(context.Context, string, string) ([]netip.Addr, error)
	dial      func(context.Context, string, string) (net.Conn, error)
	roots     *x509.CertPool
}

var (
	errUnsupported  = errors.New("plaintext push unsupported")
	errPushEndpoint = errors.New("invalid push endpoint")
	pushLabel       = regexp.MustCompile(`^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$`)
	numericTLD      = regexp.MustCompile(`(?i)^([0-9]+|0x[0-9a-f]*)$`)
)

var pushExcluded = []netip.Prefix{
	netip.MustParsePrefix("0.0.0.0/8"), netip.MustParsePrefix("100.64.0.0/10"),
	netip.MustParsePrefix("168.63.129.16/32"), // Azure platform virtual IP
	netip.MustParsePrefix("192.0.0.0/24"), netip.MustParsePrefix("192.0.2.0/24"),
	netip.MustParsePrefix("192.88.99.0/24"), netip.MustParsePrefix("198.18.0.0/15"),
	netip.MustParsePrefix("198.51.100.0/24"), netip.MustParsePrefix("203.0.113.0/24"),
	netip.MustParsePrefix("240.0.0.0/4"), netip.MustParsePrefix("2001::/23"),
	netip.MustParsePrefix("2001:db8::/32"), netip.MustParsePrefix("2002::/16"),
	netip.MustParsePrefix("3fff::/20"),
}

func publicPushIP(ip netip.Addr) bool {
	if !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.Is4In6() || ip.Zone() != "" ||
		(ip.Is6() && ip.As16()[0]>>5 != 1) {
		return false
	}
	for _, p := range pushExcluded {
		if p.Contains(ip) {
			return false
		}
	}
	return true
}

func pushURL(raw string) (*url.URL, error) {
	if len(raw) > 4096 || !strings.HasPrefix(raw, "https://") || strings.ContainsAny(raw, "%#\\ <>\"{}|^\x60") {
		return nil, errPushEndpoint
	}
	u, err := url.Parse(raw)
	if err != nil || u.User != nil || u.Host == "" || strings.HasSuffix(u.Host, ":") {
		return nil, errPushEndpoint
	}
	if port := u.Port(); port != "" {
		n, err := strconv.ParseUint(port, 10, 16)
		if err != nil || n == 0 {
			return nil, errPushEndpoint
		}
	}
	host := u.Hostname()
	if ip, err := netip.ParseAddr(host); err == nil {
		if !publicPushIP(ip) || ip.Is6() != strings.HasPrefix(u.Host, "[") {
			return nil, errPushEndpoint
		}
	} else {
		labels := strings.Split(host, ".")
		if len(host) > 253 || len(labels) < 2 || strings.ContainsAny(u.Host, "[]") || numericTLD.MatchString(labels[len(labels)-1]) {
			return nil, errPushEndpoint
		}
		for _, part := range labels {
			if !pushLabel.MatchString(part) {
				return nil, errPushEndpoint
			}
		}
	}
	return u, nil
}

func (w webPush) resolve(ctx context.Context, host string) ([]netip.Addr, error) {
	// Literal addresses were checked by pushURL.
	if ip, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{ip}, nil
	}
	lookup := w.lookup
	if lookup == nil {
		// The Go resolver preserves A versus mapped AAAA. Never Unmap the answer.
		lookup = (&net.Resolver{PreferGo: true, StrictErrors: true}).LookupNetIP
	}
	ips, err := lookup(ctx, "ip", host+".")
	if err != nil || len(ips) == 0 {
		return nil, errPushEndpoint
	}
	for _, ip := range ips {
		if !publicPushIP(ip) {
			return nil, errPushEndpoint
		}
	}
	return ips, nil
}
