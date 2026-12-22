package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"sync"
	"testing"
	"testing/iotest"
	"time"
)

func testHello(t testing.TB, sni string, sid []byte, includeTLS13 bool, ticket []byte) []byte {
	t.Helper()
	if len(sid) != 32 {
		t.Fatal("test session id must be 32 bytes")
	}
	ext := func(kind uint16, data []byte) []byte {
		out := make([]byte, 4+len(data))
		binary.BigEndian.PutUint16(out[0:2], kind)
		binary.BigEndian.PutUint16(out[2:4], uint16(len(data)))
		copy(out[4:], data)
		return out
	}
	serverName := []byte(sni)
	sniData := make([]byte, 5+len(serverName))
	binary.BigEndian.PutUint16(sniData[0:2], uint16(3+len(serverName)))
	sniData[2] = 0
	binary.BigEndian.PutUint16(sniData[3:5], uint16(len(serverName)))
	copy(sniData[5:], serverName)
	alpnData := []byte{0, 3, 2, 'h', '2'}
	var extensions []byte
	if sni != "" {
		extensions = append(extensions, ext(0, sniData)...)
	}
	extensions = append(extensions, ext(16, alpnData)...)
	extensions = append(extensions, ext(23, nil)...)
	if ticket != nil {
		extensions = append(extensions, ext(35, ticket)...)
	}
	if includeTLS13 {
		extensions = append(extensions, ext(43, []byte{4, 0x03, 0x04, 0x03, 0x03})...)
	} else {
		extensions = append(extensions, ext(43, []byte{2, 0x03, 0x03})...)
	}
	body := make([]byte, 0, 2+32+1+32+2+2+1+1+2+len(extensions))
	body = binary.BigEndian.AppendUint16(body, 0x0303)
	body = append(body, bytes.Repeat([]byte{0x11}, 32)...)
	body = append(body, 32)
	body = append(body, sid...)
	body = binary.BigEndian.AppendUint16(body, 2)
	body = binary.BigEndian.AppendUint16(body, 0xc02f)
	body = append(body, 1, 0)
	body = binary.BigEndian.AppendUint16(body, uint16(len(extensions)))
	body = append(body, extensions...)
	msg := make([]byte, 4+len(body))
	msg[0] = 1
	msg[1] = byte(len(body) >> 16)
	msg[2] = byte(len(body) >> 8)
	msg[3] = byte(len(body))
	copy(msg[4:], body)
	return recordOf(22, msg)
}

func recordOf(typ byte, payload []byte) []byte {
	out := make([]byte, 5+len(payload))
	out[0] = typ
	out[1], out[2] = 3, 3
	binary.BigEndian.PutUint16(out[3:5], uint16(len(payload)))
	copy(out[5:], payload)
	return out
}

func serverHelloRecord(t testing.TB, sid []byte, full bool) []byte {
	t.Helper()
	ext := func(kind uint16, data []byte) []byte {
		out := make([]byte, 4+len(data))
		binary.BigEndian.PutUint16(out[0:2], kind)
		binary.BigEndian.PutUint16(out[2:4], uint16(len(data)))
		copy(out[4:], data)
		return out
	}
	body := make([]byte, 0)
	body = binary.BigEndian.AppendUint16(body, 0x0303)
	body = append(body, bytes.Repeat([]byte{0x22}, 32)...)
	body = append(body, byte(len(sid)))
	body = append(body, sid...)
	body = binary.BigEndian.AppendUint16(body, 0xc02f)
	body = append(body, 0)
	var extensions []byte
	extensions = append(extensions, ext(23, nil)...)
	extensions = append(extensions, ext(16, []byte{0, 3, 2, 'h', '2'})...)
	body = binary.BigEndian.AppendUint16(body, uint16(len(extensions)))
	body = append(body, extensions...)
	msg := append([]byte{2, byte(len(body) >> 16), byte(len(body) >> 8), byte(len(body))}, body...)
	wire := recordOf(22, msg)
	if !full {
		wire = append(wire, recordOf(20, []byte{1})...)
	}
	return wire
}

func TestParseClientHelloFragmentedAndTrailing(t *testing.T) {
	rawRecord := testHello(t, "max.ru", bytes.Repeat([]byte{1}, 32), true, []byte("ticket"))
	msg := rawRecord[5:]
	all := append(recordOf(22, msg[:1]), recordOf(22, msg[1:3])...)
	all = append(all, recordOf(22, msg[3:30])...)
	rest := append(append([]byte{}, msg[30:]...), 9, 8, 7)
	all = append(all, recordOf(22, rest)...)
	prefix, raw, err := readClientHello(iotest.OneByteReader(bytes.NewReader(all)), 16, 84<<10, 65536)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(prefix, all) || !bytes.Equal(raw, msg) {
		t.Fatal("fragmented ClientHello prefix or message mismatch")
	}
	hello, err := parseClientHello(raw)
	if err != nil {
		t.Fatal(err)
	}
	if hello.SNI != "max.ru" || len(hello.SessionID) != 32 || len(hello.Ticket) != 6 || !hello.EMS {
		t.Fatalf("unexpected parsed hello: %+v", hello)
	}
	if len(hello.SupportedVersions) != 2 || hello.SupportedVersions[0] != 0x0304 {
		t.Fatalf("unexpected supported versions: %v", hello.SupportedVersions)
	}
}

func admits(t testing.TB, d *Dispatcher, rt *route, hello *clientHello) bool {
	t.Helper()
	ok, err := d.admit(rt, hello)
	if err != nil {
		t.Errorf("admit: %v", err)
	}
	return ok
}

func TestRoute12MACAdmissionReplayAndStaleness(t *testing.T) {
	rt := &route{key: bytes.Repeat([]byte{5}, 32)}
	now := time.Unix(6000, 0) // bucket 200
	sid := bytes.Repeat([]byte{2}, 32)
	rawRecord := testHello(t, "max.ru", sid, true, nil)
	raw := rawRecord[5:]
	hello, err := parseClientHello(raw)
	if err != nil {
		t.Fatal(err)
	}
	tag, err := route12MAC(rt, now.Unix()/route12BucketWindow, hello.Raw, hello.SessionIDOffset, 32)
	if err != nil {
		t.Fatal(err)
	}
	rawRecord = testHello(t, "max.ru", tag, true, nil)
	raw = rawRecord[5:]
	hello, err = parseClientHello(raw)
	if err != nil {
		t.Fatal(err)
	}
	d := newDispatcher(&runtimeConfig{maxPending: 8})
	d.now = func() time.Time { return now }
	if !admits(t, d, rt, hello) {
		t.Fatal("valid SID-MAC rejected")
	}
	if admits(t, d, rt, hello) {
		t.Fatal("replayed ClientHello admitted")
	}
	stale := testHello(t, "max.ru", sid, true, nil)[5:]
	staleHello, _ := parseClientHello(stale)
	oldTag, _ := route12MAC(rt, 100, staleHello.Raw, staleHello.SessionIDOffset, 32)
	staleHello, _ = parseClientHello(testHello(t, "max.ru", oldTag, true, nil)[5:])
	if admits(t, d, rt, staleHello) {
		t.Fatal("stale SID-MAC admitted")
	}
}

func inspectLocalServerFlight(wire []byte, hello *clientHello, resumeOnly bool) (bool, error) {
	return new(serverFlight).inspect(wire, hello, resumeOnly)
}

func TestInspectLocalServerFlight(t *testing.T) {
	helloRaw := testHello(t, "max.ru", bytes.Repeat([]byte{3}, 32), true, []byte("ticket"))[5:]
	hello, err := parseClientHello(helloRaw)
	if err != nil {
		t.Fatal(err)
	}
	full := serverHelloRecord(t, hello.SessionID, true)
	if ready, err := inspectLocalServerFlight(full, hello, false); err != nil || !ready {
		t.Fatalf("full TLS 1.2 ServerHello rejected: ready=%v err=%v", ready, err)
	}
	certificate := recordOf(22, []byte{11, 0, 0, 3, 0, 0, 0})
	if ready, err := inspectLocalServerFlight(append(append([]byte{}, full...), certificate...), hello, true); err == nil || ready {
		t.Fatalf("full handshake admitted in resume-only mode: ready=%v err=%v", ready, err)
	}
	abbrev := serverHelloRecord(t, hello.SessionID, false)
	if ready, err := inspectLocalServerFlight(abbrev[:len(abbrev)-6], hello, true); err != nil || ready {
		t.Fatalf("partial abbreviated flight misclassified: ready=%v err=%v", ready, err)
	}
	if ready, err := inspectLocalServerFlight(abbrev, hello, true); err != nil || !ready {
		t.Fatalf("abbreviated flight rejected: ready=%v err=%v", ready, err)
	}
	if ready, err := inspectLocalServerFlight(abbrev, hello, false); err != nil || !ready {
		t.Fatalf("abbreviated ServerHello rejected in full mode: ready=%v err=%v", ready, err)
	}
}

func signedTestHello(t testing.TB, rt *route, bucket int64, ticket []byte) *clientHello {
	t.Helper()
	raw := testHello(t, rt.sni, make([]byte, 32), true, ticket)[5:]
	h, err := parseClientHello(raw)
	if err != nil {
		t.Fatal(err)
	}
	tag, err := route12MAC(rt, bucket, raw, h.SessionIDOffset, len(h.SessionID))
	if err != nil {
		t.Fatal(err)
	}
	copy(raw[h.SessionIDOffset:], tag)
	return h
}

func TestReplayBucketBoundaries(t *testing.T) {
	rt := &route{sni: "site.test", key: bytes.Repeat([]byte{7}, 32)}
	d := newDispatcher(&runtimeConfig{maxPending: 2})
	now := time.Unix(6000, 0)
	d.now = func() time.Time { return now }
	signed := func(bucket int64) *clientHello {
		return signedTestHello(t, rt, bucket, nil)
	}
	future := signed(201)
	var wg sync.WaitGroup
	accepted := make(chan bool, 16)
	for range cap(accepted) {
		wg.Go(func() { accepted <- admits(t, d, rt, future) })
	}
	wg.Wait()
	close(accepted)
	n := 0
	for ok := range accepted {
		if ok {
			n++
		}
	}
	if n != 1 || !admits(t, d, rt, signed(199)) || !admits(t, d, rt, signed(200)) {
		t.Fatal("expected one admission per valid signed hello")
	}
	now = time.Unix(202*route12BucketWindow+29, 0)
	if !admits(t, d, rt, signed(202)) || admits(t, d, rt, future) || admits(t, d, rt, signed(200)) || len(d.seen) != 2 {
		t.Fatal("wrong replay lifetime at the end of the acceptance window")
	}
	now = now.Add(time.Second)
	if !admits(t, d, rt, signed(203)) || admits(t, d, rt, future) || d.seen[201] != nil {
		t.Fatal("expired bucket still active")
	}
}

func TestOptionalPublicFallback(t *testing.T) {
	target, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer target.Close()
	go func() {
		for {
			c, err := target.Accept()
			if err != nil {
				return
			}
			_, _ = io.Copy(c, c)
			c.Close()
		}
	}()
	cfg := Config{Listen: "127.0.0.1:443", Routes: []RouteConfig{{
		SNI: "site.test", Key: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
		Local: "127.0.0.1:0", Target: target.Addr().String(),
	}}}
	cfg.FallbackSNI = "missing.test"
	if _, err := buildRuntimeConfig(cfg); err == nil {
		t.Fatal("unconfigured fallback accepted")
	}
	for _, fallback := range []string{"", "SITE.test"} {
		cfg.FallbackSNI = fallback
		rc, err := buildRuntimeConfig(cfg)
		if err != nil {
			t.Fatal(err)
		}
		d := newDispatcher(rc)
		for _, sni := range []string{"", "other.test", "bad..test"} {
			// Even a tag computed with the fallback key cannot authorize
			// a name that has no exact route.
			wire := testHello(t, sni, make([]byte, 32), true, nil)
			tag, err := route12MAC(rc.routes["site.test"], time.Now().Unix()/route12BucketWindow, wire[5:], 39, 32)
			if err != nil {
				t.Fatal(err)
			}
			wire = testHello(t, sni, tag, true, nil)
			c := runDispatcherClient(t, d, wire)
			got := make([]byte, len(wire))
			n, err := io.ReadFull(c, got)
			c.Close()
			if fallback == "" || sni == "bad..test" {
				if n != 0 || err != io.EOF {
					t.Fatalf("expected close for fallback=%q sni=%q: %d %v", fallback, sni, n, err)
				}
			} else if err != nil || !bytes.Equal(got, wire) {
				t.Fatalf("public fallback failed for %q: %v", sni, err)
			}
		}
	}
}

func TestLocalGateWithholdsInvalidFlightAndPreservesReadAhead(t *testing.T) {
	h, err := parseClientHello(testHello(t, "entry.test", bytes.Repeat([]byte{1}, 32), true, []byte("ticket"))[5:])
	if err != nil {
		t.Fatal(err)
	}
	gate := responseGate{hello: h, resumeOnly: true}
	full := serverHelloRecord(t, h.SessionID, true)
	for _, valid := range []bool{false, true} {
		r, w := net.Pipe()
		r.SetReadDeadline(time.Now().Add(time.Second))
		last := recordOf(22, []byte{11, 0, 0, 0})
		if valid {
			last = append(recordOf(20, []byte{1}), recordOf(22, []byte("tail"))...)
		}
		go func() {
			defer w.Close()
			_, _ = w.Write(full[:3])
			_, _ = w.Write(full[3:])
			_, _ = w.Write(last)
		}()
		var got bytes.Buffer
		err := gate.forwardHello(&got, r)
		r.Close()
		if valid && (err != nil || !bytes.Equal(got.Bytes(), append(bytes.Clone(full), last...))) {
			t.Fatalf("valid flight was changed: %v", err)
		}
		if !valid && (err == nil || got.Len() != 0) {
			t.Fatalf("released %d bytes of a full handshake in resume-only mode", got.Len())
		}
	}
}

func TestSpliceRoutesBySIDMAC(t *testing.T) {
	key := bytes.Repeat([]byte{4}, 32)
	targetLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer targetLn.Close()
	localLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer localLn.Close()
	go func() {
		for range 3 {
			conn, err := targetLn.Accept()
			if err != nil {
				return
			}
			_, _ = io.Copy(conn, conn)
			conn.Close()
		}
	}()
	go func() {
		conn, err := localLn.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		_, helloRaw, err := readClientHello(conn, 16, 84<<10, 65536)
		if err != nil {
			return
		}
		hello, _ := parseClientHello(helloRaw)
		if hello == nil {
			return
		}
		_, _ = conn.Write(serverHelloRecord(t, hello.SessionID, false))
		_, _ = conn.Write([]byte("local"))
		_, _ = io.Copy(conn, conn)
	}()
	cfg := &runtimeConfig{
		handshakeTimeout:    2 * time.Second,
		dialTimeout:         time.Second,
		serverHelloTimeout:  2 * time.Second,
		maxRecords:          16,
		maxClientHelloBytes: 84 << 10,
		maxMessageBytes:     65536,
		maxPending:          8,
		routes: map[string]*route{
			"max.ru": {sni: "max.ru", key: key, target: targetLn.Addr().String(), local: localLn.Addr().String()},
		},
	}
	d := newDispatcher(cfg)
	now := time.Now()
	d.now = func() time.Time { return now }
	// Ordinary branch: no valid SID-MAC goes to the raw TCP target echo.
	ordinary := testHello(t, "max.ru", bytes.Repeat([]byte{7}, 32), true, nil)
	ordinaryConn := runDispatcherClient(t, d, ordinary)
	echo := make([]byte, len(ordinary))
	if _, err := io.ReadFull(ordinaryConn, echo); err != nil || !bytes.Equal(echo, ordinary) {
		t.Fatalf("ordinary branch echo failed: %v", err)
	}
	ordinaryConn.Close()
	// Authenticated branch: valid SID-MAC goes to the local TLS 1.2 endpoint.
	base := testHello(t, "max.ru", bytes.Repeat([]byte{0}, 32), true, nil)[5:]
	hello, _ := parseClientHello(base)
	tag, _ := route12MAC(cfg.routes["max.ru"], now.Unix()/30, hello.Raw, hello.SessionIDOffset, 32)
	authenticated := testHello(t, "max.ru", tag, true, nil)
	localConn := runDispatcherClient(t, d, authenticated)
	defer localConn.Close()
	// Read the server hello flight and the local marker written by the fake local endpoint.
	buf := make([]byte, 4096)
	var got []byte
	for !bytes.Contains(got, []byte("local")) {
		n, err := localConn.Read(buf)
		if err != nil {
			t.Fatal(err)
		}
		got = append(got, buf[:n]...)
	}
	if !bytes.HasPrefix(got, []byte{22, 3, 3}) {
		t.Fatalf("local branch response = %q", got)
	}
	// TCP segmentation and TLS record boundaries must not change replay identity.
	msg := authenticated[5:]
	fragmented := append(recordOf(22, msg[:2]), recordOf(22, msg[2:])...)
	for _, wire := range [][]byte{authenticated, fragmented} {
		replayed := runDispatcherClient(t, d, wire[:5])
		if err := writeAll(replayed, wire[5:]); err != nil {
			t.Fatal(err)
		}
		got := make([]byte, len(wire))
		if _, err := io.ReadFull(replayed, got); err != nil || !bytes.Equal(got, wire) {
			t.Fatalf("replayed ClientHello did not reach the public target intact: %v", err)
		}
		replayed.Close()
	}
}

func markerEndpoint(t *testing.T, marker string, want int) (string, <-chan []byte) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	received := make(chan []byte, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		_ = c.SetDeadline(time.Now().Add(2 * time.Second))
		buf := make([]byte, want)
		if _, err := io.ReadFull(c, buf); err != nil {
			return
		}
		received <- buf
		_, _ = c.Write([]byte(marker))
	}()
	return ln.Addr().String(), received
}

func TestFallbackCertZeroRoutesUnmatchedToNginxLocal(t *testing.T) {
	const key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
	baseHello := func(sni string) []byte {
		return testHello(t, sni, make([]byte, 32), true, nil)
	}
	malformed := baseHello("")
	msg := malformed[5:]
	msg[len(msg)-5] = 1 // malformed supported_versions after the parsed fields
	malformed = recordOf(22, msg)

	run := func(t *testing.T, cert *int, malformedEnabled bool, wire []byte, wantMarker string) {
		t.Helper()
		targetAddr, targetGot := markerEndpoint(t, "target", len(wire))
		localAddr, localGot := markerEndpoint(t, "local", len(wire))
		cfg := Config{
			Listen: "127.0.0.1:443", FallbackSNI: "site.test", FallbackCert: cert,
			FallbackMalformed: malformedEnabled,
			Routes: []RouteConfig{{
				SNI: "site.test", Target: targetAddr, Local: localAddr, Key: key,
			}},
		}
		rc, err := buildRuntimeConfig(cfg)
		if err != nil {
			t.Fatal(err)
		}
		d := newDispatcher(rc)
		client := runDispatcherClient(t, d, wire)
		defer client.Close()
		marker := make([]byte, len(wantMarker))
		if _, err := io.ReadFull(client, marker); err != nil {
			t.Fatal(err)
		}
		if string(marker) != wantMarker {
			t.Fatalf("marker = %q, want %q", marker, wantMarker)
		}
		gotCh, otherCh := targetGot, localGot
		if wantMarker == "local" {
			gotCh, otherCh = localGot, targetGot
		}
		select {
		case got := <-gotCh:
			if !bytes.Equal(got, wire) {
				t.Fatal("fallback endpoint received altered ClientHello")
			}
		case <-time.After(2 * time.Second):
			t.Fatal("expected fallback endpoint did not receive ClientHello")
		}
		select {
		case <-otherCh:
			t.Fatal("wrong fallback endpoint received the connection")
		case <-time.After(50 * time.Millisecond):
		}
	}

	t.Run("no-sni-direct-default", func(t *testing.T) {
		run(t, nil, false, baseHello(""), "target")
	})
	t.Run("unknown-sni-direct-one", func(t *testing.T) {
		run(t, intPtr(1), false, baseHello("other.test"), "target")
	})
	t.Run("no-sni-nginx-zero", func(t *testing.T) {
		run(t, intPtr(0), false, baseHello(""), "local")
	})
	t.Run("unknown-sni-nginx-zero", func(t *testing.T) {
		run(t, intPtr(0), false, baseHello("other.test"), "local")
	})
	t.Run("known-sni-unauthorized-still-target", func(t *testing.T) {
		run(t, intPtr(0), false, baseHello("site.test"), "target")
	})
	t.Run("malformed-nginx-zero", func(t *testing.T) {
		run(t, intPtr(0), true, malformed, "local")
	})
	t.Run("malformed-direct-one", func(t *testing.T) {
		run(t, intPtr(1), true, malformed, "target")
	})
}

func runDispatcherClient(t *testing.T, d *Dispatcher, hello []byte) net.Conn {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	conn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	// Accept before closing the listener, even if the client's first
	// write fits entirely in the local TCP send buffer.
	server, err := ln.Accept()
	if err != nil {
		t.Fatal(err)
	}
	go d.handleConn(context.Background(), server)
	_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
	if _, err := conn.Write(hello); err != nil {
		t.Fatal(err)
	}
	return conn
}
