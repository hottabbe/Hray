package main

import (
	"bytes"
	"crypto/tls"
	"encoding/binary"
	"io"
	"net"
	"testing"
	"time"
)

func tunnelOffer(t *testing.T, alpn []string) *clientHello {
	t.Helper()
	client, server := net.Pipe()
	defer server.Close()
	defer client.Close()
	server.SetDeadline(time.Now().Add(2 * time.Second))
	c := tls.Client(client, &tls.Config{
		ServerName: "entry.test", MinVersion: tls.VersionTLS13, MaxVersion: tls.VersionTLS13,
		CurvePreferences: []tls.CurveID{tls.X25519}, NextProtos: alpn, SessionTicketsDisabled: true,
	})
	go c.Handshake()
	_, raw, err := readClientHello(server, 16, 84<<10, 65536)
	if err != nil {
		t.Fatal(err)
	}
	h, err := parseClientHello(raw)
	if err != nil {
		t.Fatal(err)
	}
	return h
}

func tunnelServerHello(h *clientHello, ext []byte) []byte {
	body := append([]byte{3, 3}, bytes.Repeat([]byte{17}, 32)...)
	body = append(append(body, 32), h.SessionID...)
	body = append(body, 0x13, 1, 0)
	body = binary.BigEndian.AppendUint16(body, uint16(len(ext)))
	body = append(body, ext...)
	return append([]byte{2, 0, 0, byte(len(body))}, body...)
}

func TestTLS13FullRoute(t *testing.T) {
	h := tunnelOffer(t, nil)
	if !h.fullTLS13Offer() || tunnelOffer(t, []string{"h2"}).fullTLS13Offer() {
		t.Fatal("wrong TLS 1.3 ALPN policy")
	}
	ext := append([]byte{0, 43, 0, 2, 3, 4, 0, 51, 0, 36}, h.KeyShare[2:]...)
	target, guest := markerEndpoint(t, "guest", len(h.Raw)+5)
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	cfg := Config{Listen: "127.0.0.1:0", FallbackSNI: h.SNI, Routes: []RouteConfig{{
		SNI: h.SNI, Target: target, Local: ln.Addr().String(), Direct: "tls13-full",
		Key: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
	}}}
	rc, err := buildRuntimeConfig(cfg)
	if err != nil {
		t.Fatal(err)
	}
	cfg.FallbackCert = intPtr(0)
	if _, err := buildRuntimeConfig(cfg); err == nil {
		t.Fatal("private TLS 1.3 listener used for unmatched guests")
	}
	d := newDispatcher(rc)
	sign := func(h *clientHello) []byte {
		sid, err := route12MAC(rc.routes[h.SNI], d.now().Unix()/route12BucketWindow, h.Raw, h.SessionIDOffset, len(h.SessionID))
		if err != nil {
			t.Fatal(err)
		}
		copy(h.SessionID, sid)
		return recordOf(22, h.Raw)
	}
	bad := runDispatcherClient(t, d, sign(tunnelOffer(t, []string{"h2"})))
	if _, err := bad.Read(make([]byte, 1)); err != io.EOF {
		t.Fatalf("signed incompatible offer did not close: %v", err)
	}
	wire := sign(h)
	reply := recordOf(22, tunnelServerHello(h, ext))
	go func() {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		conn.SetDeadline(time.Now().Add(2 * time.Second))
		b := make([]byte, len(wire))
		if _, err := io.ReadFull(conn, b); err == nil && bytes.Equal(b, wire) {
			conn.Write(reply)
		}
	}()
	for _, want := range [][]byte{reply, []byte("guest")} {
		c := runDispatcherClient(t, d, wire)
		got := make([]byte, len(want))
		if _, err := io.ReadFull(c, got); err != nil || !bytes.Equal(got, want) {
			t.Fatalf("unexpected TLS 1.3 route or replay: %v", err)
		}
		c.Close()
	}
	if !bytes.Equal(<-guest, wire) {
		t.Fatal("changed public ClientHello")
	}
}

func TestTLS13FullGate(t *testing.T) {
	offer := tunnelOffer(t, nil)
	ext := append([]byte{0, 43, 0, 2, 3, 4, 0, 51, 0, 36}, offer.KeyShare[2:]...)
	for _, name := range []string{"valid", "legacy-gate", "downgrade", "session", "group", "psk", "ticket",
		"psk-selected", "retry", "missing-share", "duplicate", "version", "trailing"} {
		t.Run(name, func(t *testing.T) {
			h := *offer
			msg := tunnelServerHello(&h, ext)
			switch name {
			case "downgrade":
				msg = serverHelloRecord(t, h.SessionID, true)[5:]
			case "session":
				msg[39] ^= 1
			case "group":
				msg[len(msg)-35] = 23
			case "psk":
				h.HasPSK = true
			case "ticket":
				h.Ticket = []byte{}
			case "psk-selected":
				msg = tunnelServerHello(&h, append(bytes.Clone(ext), 0, 41, 0, 2, 0, 0))
			case "retry":
				copy(msg[6:], helloRetryRequestRandom[:])
			case "missing-share":
				msg = tunnelServerHello(&h, ext[:6])
			case "duplicate":
				msg = tunnelServerHello(&h, append(bytes.Clone(ext), ext[:6]...))
			case "version":
				msg[len(msg)-len(ext)+5] = 3
			case "trailing":
				msg = append(msg, 11)
			}
			wire := append(recordOf(22, msg[:23]), recordOf(22, msg[23:])...)
			var out bytes.Buffer
			gate := responseGate{hello: &h, tls13Full: name != "legacy-gate"}
			err := gate.forwardHello(&out, flightReader{src: bytes.NewReader(wire), step: 3})
			if name == "valid" {
				if err != nil || !bytes.Equal(out.Bytes(), wire) {
					t.Fatalf("valid fragmented flight rejected: %v", err)
				}
			} else if err == nil || out.Len() != 0 {
				t.Fatal("invalid TLS 1.3 selection passed gate")
			}
		})
	}
}
