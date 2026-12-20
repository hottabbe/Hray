package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"testing"
	"time"
)

func testHello(t *testing.T, sni string, sid []byte, includeTLS13 bool, ticket []byte) []byte {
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
	extensions = append(extensions, ext(0, sniData)...)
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

func serverHelloRecord(t *testing.T, sid []byte, full bool) []byte {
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
	prefix, raw, err := readClientHello(bytes.NewReader(all), 16, 84<<10, 65536)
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
	if !d.admit(rt, hello) {
		t.Fatal("valid SID-MAC rejected")
	}
	if d.admit(rt, hello) {
		t.Fatal("replayed ClientHello admitted")
	}
	stale := testHello(t, "max.ru", sid, true, nil)[5:]
	staleHello, _ := parseClientHello(stale)
	oldTag, _ := route12MAC(rt, 100, staleHello.Raw, staleHello.SessionIDOffset, 32)
	staleHello, _ = parseClientHello(testHello(t, "max.ru", oldTag, true, nil)[5:])
	if d.admit(rt, staleHello) {
		t.Fatal("stale SID-MAC admitted")
	}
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
		conn, err := targetLn.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		_, _ = io.Copy(conn, conn)
	}()
	go func() {
		conn, err := localLn.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		buf := make([]byte, 4096)
		n, _ := conn.Read(buf)
		if n == 0 {
			return
		}
		helloRaw := buf[5:n]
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
	defer ordinaryConn.Close()
	echo := make([]byte, len(ordinary))
	if _, err := io.ReadFull(ordinaryConn, echo); err != nil || !bytes.Equal(echo, ordinary) {
		t.Fatalf("ordinary branch echo failed: %v", err)
	}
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
}

func runDispatcherClient(t *testing.T, d *Dispatcher, hello []byte) net.Conn {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		d.handleConn(context.Background(), conn)
	}()
	conn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
	if _, err := conn.Write(hello); err != nil {
		t.Fatal(err)
	}
	return conn
}
