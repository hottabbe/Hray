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

// Model short TCP reads independently of TLS record boundaries.
type flightReader struct {
	net.Conn
	src  *bytes.Reader
	step int
}

func (r flightReader) Read(p []byte) (int, error) {
	return r.src.Read(p[:min(len(p), r.step)])
}
func (flightReader) SetReadDeadline(time.Time) error { return nil }

func fragmentedHello(t testing.TB) (*clientHello, []byte) {
	t.Helper()
	h, err := parseClientHello(testHello(t, "entry.test", make([]byte, 32), true, []byte("ticket"))[5:])
	if err != nil {
		t.Fatal(err)
	}
	msg := serverHelloRecord(t, h.SessionID, true)[5:]
	var wire []byte
	for _, v := range msg {
		wire = append(wire, recordOf(recordTypeHandshake, []byte{v})...)
	}
	// A ticket may span several records, even in the middle of its header.
	wire = append(wire, recordOf(recordTypeHandshake, []byte{4, 0})...)
	wire = append(wire, recordOf(recordTypeHandshake, []byte{0, 7, 0, 0, 0, 1, 0, 1, 1})...)
	return h, append(wire, recordOf(recordTypeCCS, []byte{1})...)
}

func TestFragmentedServerFlight(t *testing.T) {
	h, wire := fragmentedHello(t)
	gate := responseGate{hello: h, resumeOnly: true}
	for _, step := range []int{1, 3, 5, 37, len(wire)} {
		for _, end := range []int{len(wire) - 1, len(wire)} {
			in := flightReader{src: bytes.NewReader(wire[:end]), step: step}
			var out bytes.Buffer
			err := gate.forwardHello(&out, in)
			if end == len(wire) {
				if err != nil || !bytes.Equal(out.Bytes(), wire) {
					t.Fatalf("step=%d: corrupted flight: %v", step, err)
				}
			} else if err != io.ErrUnexpectedEOF || out.Len() != 0 {
				t.Fatalf("step=%d: truncated CCS released %d bytes: %v", step, out.Len(), err)
			}
		}
	}
}

func TestInvalidServerNegotiation(t *testing.T) {
	h, _ := fragmentedHello(t)
	gate := responseGate{hello: h}
	for _, name := range []string{"duplicate-extension", "unoffered-suite"} {
		t.Run(name, func(t *testing.T) {
			msg := serverHelloRecord(t, h.SessionID, true)[5:]
			off := 4 + 2 + 32 + 1 + len(h.SessionID)
			if name == "duplicate-extension" {
				msg = append(msg, 0, 23, 0, 0)
				msg[3] += 4
				msg[off+4] += 4
			} else {
				binary.BigEndian.PutUint16(msg[off:], 0xc030)
			}
			in := flightReader{src: bytes.NewReader(recordOf(22, msg)), step: 7}
			var out bytes.Buffer
			if err := gate.forwardHello(&out, in); err == nil || out.Len() != 0 {
				t.Fatalf("released %d bytes before validating ServerHello", out.Len())
			}
		})
	}
}

func TestResumeOnlyTicketFraming(t *testing.T) {
	h, _ := fragmentedHello(t)
	gate := responseGate{hello: h, resumeOnly: true}
	ticket := recordOf(22, []byte{4, 0, 0, 7, 0, 0, 0, 1, 0, 1, 1})
	bad := bytes.Clone(ticket)
	bad[len(bad)-2] = 2
	for _, invalid := range [][]byte{bad, append(bytes.Clone(ticket), ticket...), recordOf(22, []byte{4, 0, 0, 0})} {
		wire := append(serverHelloRecord(t, h.SessionID, true), invalid...)
		wire = append(wire, recordOf(20, []byte{1})...)
		var out bytes.Buffer
		err := gate.forwardHello(&out, flightReader{src: bytes.NewReader(wire), step: 3})
		if err == nil || out.Len() != 0 {
			t.Fatalf("released %d bytes for invalid ticket", out.Len())
		}
	}
}

func TestPublicParseErrorFallback(t *testing.T) {
	origin, err := net.ListenTCP("tcp", &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer origin.Close()
	config := Config{Listen: "127.0.0.1:443", MaxPending: 1, FallbackMalformed: true,
		Routes: []RouteConfig{{
			SNI: "entry.test", Target: origin.Addr().String(), Local: "127.0.0.1:0",
			Key: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
		}}}
	if _, err := buildRuntimeConfig(config); err == nil {
		t.Fatal("enabled error forwarding without a default site")
	}
	config.FallbackSNI = "entry.test"
	rc, err := buildRuntimeConfig(config)
	if err != nil {
		t.Fatal(err)
	}
	d := newDispatcher(rc)
	msg := testHello(t, "entry.test", make([]byte, 32), true, nil)[5:]
	msg[len(msg)-5] = 1 // malformed supported_versions after the known SNI
	tag, err := route12MAC(rc.routes["entry.test"], time.Now().Unix()/route12BucketWindow, msg, 39, 32)
	if err != nil {
		t.Fatal(err)
	}
	copy(msg[39:71], tag)
	wire := append(recordOf(22, msg[:2]), recordOf(22, msg[2:])...)
	client := runDispatcherClient(t, d, wire)
	defer client.Close()
	origin.SetDeadline(time.Now().Add(2 * time.Second))
	server, err := origin.AcceptTCP()
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	server.SetDeadline(time.Now().Add(2 * time.Second))
	got := make([]byte, len(wire))
	if _, err := io.ReadFull(server, got); err != nil || !bytes.Equal(got, wire) {
		t.Fatal("origin did not receive the exact fragmented Hello")
	}
	alert := recordOf(21, []byte{2, 50})
	if _, err := server.Write(alert); err != nil {
		t.Fatal(err)
	}
	if err := server.CloseWrite(); err != nil {
		t.Fatal(err)
	}
	if got, err := io.ReadAll(client); err != nil || !bytes.Equal(got, alert) {
		t.Fatal("did not preserve the origin's alert and FIN")
	}
	if len(d.seen) != 0 {
		t.Fatal("tried to authenticate a malformed Hello")
	}
}

func TestDispatcherCancellation(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	d := newDispatcher(&runtimeConfig{
		handshakeTimeout: time.Minute, dialTimeout: time.Second, maxRecords: 16,
		maxMessageBytes: 65536, maxClientHelloBytes: 84 << 10, maxPending: 1,
		fallbackTarget: ln.Addr().String(),
	})
	for _, phase := range []string{"hello", "copy"} {
		t.Run(phase, func(t *testing.T) {
			ctx, cancel := context.WithCancel(t.Context())
			defer cancel()
			c, peer := net.Pipe()
			defer c.Close()
			c.SetDeadline(time.Now().Add(3 * time.Second))
			done := make(chan struct{})
			go func() {
				d.handleConn(ctx, peer)
				close(done)
			}()
			wire := testHello(t, "entry.test", make([]byte, 32), true, nil)
			if phase == "hello" {
				wire = wire[:1]
			}
			if _, err := c.Write(wire); err != nil {
				t.Fatal(err)
			}
			if phase == "copy" {
				ln.(*net.TCPListener).SetDeadline(time.Now().Add(3 * time.Second))
				up, err := ln.Accept()
				if err != nil {
					t.Fatal(err)
				}
				defer up.Close()
				up.SetDeadline(time.Now().Add(3 * time.Second))
				if _, err := io.ReadFull(up, make([]byte, len(wire))); err != nil {
					t.Fatal(err)
				}
			}
			cancel()
			select {
			case <-done:
				if len(d.slots) != 0 {
					t.Fatal("canceled connection retained a slot")
				}
			case <-time.After(time.Second):
				t.Fatal("dispatcher blocked after cancellation")
			}
		})
	}
}

func BenchmarkClientHello(b *testing.B) {
	raw := testHello(b, "entry.test", make([]byte, 32), true, make([]byte, 1800))[5:]
	for _, name := range []string{"single", "fragmented"} {
		b.Run(name, func(b *testing.B) {
			wire := recordOf(22, raw)
			if name == "fragmented" {
				wire = nil
				for i := 0; i < len(raw); i += 256 {
					wire = append(wire, recordOf(22, raw[i:min(i+256, len(raw))])...)
				}
			}
			b.ReportAllocs()
			for b.Loop() {
				_, msg, err := readClientHello(bytes.NewReader(wire), 16, 84<<10, 65536)
				if err != nil {
					b.Fatal(err)
				}
				if _, err := parseClientHello(msg); err != nil {
					b.Fatal(err)
				}
			}
		})
	}
}

func BenchmarkServerFlight(b *testing.B) {
	h, fragmented := fragmentedHello(b)
	gate := responseGate{hello: h, resumeOnly: true}
	for _, name := range []string{"single", "fragmented"} {
		b.Run(name, func(b *testing.B) {
			wire := serverHelloRecord(b, h.SessionID, false)
			step := len(wire)
			if name == "fragmented" {
				wire, step = fragmented, 7
			}
			b.ReportAllocs()
			for b.Loop() {
				in := flightReader{src: bytes.NewReader(wire), step: step}
				if err := gate.forwardHello(io.Discard, in); err != nil {
					b.Fatal(err)
				}
			}
		})
	}
}
