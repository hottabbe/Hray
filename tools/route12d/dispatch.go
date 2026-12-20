package main

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"time"
)

const (
	recordTypeCCS       = 20
	recordTypeHandshake = 22
)

type Dispatcher struct {
	cfg   *runtimeConfig
	now   func() time.Time
	mu    sync.Mutex
	seen  map[int64]map[[32]byte]struct{} // MAC bucket -> hashes of accepted ClientHellos
	slots chan struct{}
}

func newDispatcher(cfg *runtimeConfig) *Dispatcher {
	return &Dispatcher{
		cfg:   cfg,
		now:   time.Now,
		seen:  make(map[int64]map[[32]byte]struct{}),
		slots: make(chan struct{}, cfg.maxPending),
	}
}

func route12MAC(route *route, bucket int64, rawHello []byte, sidOffset, sidLen int) ([]byte, error) {
	if sidLen != 32 || sidOffset < 0 || sidOffset > len(rawHello)-32 {
		return nil, errors.New("route12d: ClientHello has no 32-byte SessionID")
	}
	var zeroSID [32]byte
	h := hmac.New(sha256.New, route.key)
	h.Write([]byte(route12Label))
	h.Write(binary.BigEndian.AppendUint64(nil, uint64(bucket)))
	h.Write(rawHello[:sidOffset])
	h.Write(zeroSID[:])
	h.Write(rawHello[sidOffset+32:])
	return h.Sum(nil), nil
}

func (d *Dispatcher) admit(route *route, hello *clientHello) bool {
	if len(hello.SessionID) != 32 {
		return false
	}
	current := d.now().Unix() / route12BucketWindow
	var matched int64
	found := false
	for b := current - 1; b <= current+1; b++ {
		want, err := route12MAC(route, b, hello.Raw, hello.SessionIDOffset, len(hello.SessionID))
		if err == nil && hmac.Equal(hello.SessionID, want) {
			matched = b
			found = true
			break
		}
	}
	if !found {
		return false
	}
	sum := sha256.Sum256(hello.Raw)
	d.mu.Lock()
	defer d.mu.Unlock()
	// A tag is accepted only through bucket matched+1. Retire a whole
	// bucket at once instead of scanning every live hash on every dial.
	// Check the time again in case verification straddled a boundary.
	current = d.now().Unix() / route12BucketWindow
	if matched < current-1 || matched > current+1 {
		return false
	}
	for bucket := range d.seen {
		if bucket < current-1 {
			delete(d.seen, bucket)
		}
	}
	replays := d.seen[matched]
	if replays == nil {
		replays = make(map[[32]byte]struct{})
		d.seen[matched] = replays
	}
	if _, ok := replays[sum]; ok {
		return false
	}
	replays[sum] = struct{}{}
	return true
}

func (d *Dispatcher) handleConn(ctx context.Context, client net.Conn) {
	defer client.Close()
	select {
	case d.slots <- struct{}{}:
		defer func() { <-d.slots }()
	default:
		return
	}
	if tcp, ok := client.(*net.TCPConn); ok {
		_ = tcp.SetNoDelay(true)
	}
	_ = client.SetReadDeadline(time.Now().Add(d.cfg.handshakeTimeout))
	prefix, raw, err := readClientHello(client, d.cfg.maxRecords, d.cfg.maxClientHelloBytes, d.cfg.maxMessageBytes)
	if err != nil {
		return
	}
	_ = client.SetReadDeadline(time.Time{})
	hello, err := parseClientHello(raw)
	if err != nil {
		return
	}
	rt := d.cfg.routes[normalizeSNI(hello.SNI)]
	backend := d.cfg.fallbackTarget
	if rt != nil {
		backend = rt.target
	} else if backend == "" {
		return
	}
	var gate *responseGate
	if rt != nil && d.admit(rt, hello) {
		if rt.resumeOnly && len(hello.Ticket) == 0 {
			return
		}
		backend = rt.local
		gate = &responseGate{
			hello:      hello,
			resumeOnly: rt.resumeOnly,
		}
	}
	upstream, err := dialRoute(backend, d.cfg.dialTimeout)
	if err != nil {
		return
	}
	defer upstream.Close()
	if gate != nil {
		_ = upstream.SetReadDeadline(time.Now().Add(d.cfg.serverHelloTimeout))
	}
	splice(client, upstream, prefix, gate, d.cfg.dialTimeout)
}

func normalizeSNI(sni string) string { return strings.ToLower(sni) }

func splice(client, upstream net.Conn, prefix []byte, gate *responseGate, writeTimeout time.Duration) {
	if len(prefix) > 0 {
		_ = upstream.SetWriteDeadline(time.Now().Add(writeTimeout))
		if err := writeAll(upstream, prefix); err != nil {
			return
		}
		_ = upstream.SetWriteDeadline(time.Time{})
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		_, err := io.Copy(upstream, client)
		if err == nil {
			closeWrite(upstream)
		} else {
			_ = upstream.Close()
			_ = client.Close()
		}
	}()
	var err error
	if gate != nil {
		err = gate.forwardHello(client, upstream)
	}
	if err == nil {
		// Preserve the TCP fast path in both directions after the gate.
		_, err = io.Copy(client, upstream)
	}
	if err == nil {
		closeWrite(client)
	} else {
		_ = client.Close()
		_ = upstream.Close()
	}
	<-done
}

func writeAll(w io.Writer, p []byte) error {
	for len(p) > 0 {
		n, err := w.Write(p)
		if err != nil {
			return err
		}
		if n <= 0 {
			return io.ErrShortWrite
		}
		p = p[n:]
	}
	return nil
}

type closeWriter interface {
	CloseWrite() error
}

func closeWrite(conn net.Conn) {
	if cw, ok := conn.(closeWriter); ok {
		_ = cw.CloseWrite()
	}
}

// responseGate holds the local TLS server's first clear flight until it is
// confirmed to be a TLS 1.2/h2 ServerHello with EMS (and, in resume-only
// mode, an abbreviated handshake echoing the fresh SessionID).
type responseGate struct {
	hello      *clientHello
	resumeOnly bool
}

func (g *responseGate) forwardHello(client io.Writer, upstream net.Conn) error {
	var flight []byte
	tmp := make([]byte, 16<<10)
	for {
		n, err := upstream.Read(tmp)
		if n > 0 {
			if len(flight)+n > 128<<10 {
				return errors.New("route12d: local TLS flight exceeds limit")
			}
			flight = append(flight, tmp[:n]...)
			ready, checkErr := inspectLocalServerFlight(flight, g.hello, g.resumeOnly)
			if checkErr != nil {
				return checkErr
			}
			if ready {
				_ = upstream.SetReadDeadline(time.Time{})
				// Include any bytes read ahead in the same TCP read.
				return writeAll(client, flight)
			}
		}
		if err != nil {
			if err == io.EOF {
				return io.ErrUnexpectedEOF
			}
			return err
		}
	}
}

func inspectLocalServerFlight(wire []byte, hello *clientHello, resumeOnly bool) (bool, error) {
	if hello == nil {
		return false, errors.New("route12d: missing ClientHello")
	}
	data := wire
	var pending []byte
	sawHello := false
	for {
		if len(data) < 5 {
			return false, nil
		}
		typ := data[0]
		if data[1] != 3 || data[2] < 1 || data[2] > 3 {
			return false, errors.New("route12d: invalid local TLS record version")
		}
		n := int(binary.BigEndian.Uint16(data[3:5]))
		if n == 0 || n > 16384 {
			return false, errors.New("route12d: invalid local TLS record length")
		}
		if len(data) < 5+n {
			return false, nil
		}
		payload := data[5 : 5+n]
		data = data[5+n:]
		if typ == recordTypeCCS {
			if !sawHello || len(pending) != 0 || len(payload) != 1 || payload[0] != 1 {
				return false, errors.New("route12d: unexpected ChangeCipherSpec")
			}
			return true, nil
		}
		if typ != recordTypeHandshake {
			return false, fmt.Errorf("route12d: unexpected local record type %d before handshake completion", typ)
		}
		pending = append(pending, payload...)
		for len(pending) >= 4 {
			msgLen := 4 + int(pending[1])<<16 + int(pending[2])<<8 + int(pending[3])
			if msgLen < 4 || msgLen > 1<<20 {
				return false, errors.New("route12d: invalid local handshake message length")
			}
			if len(pending) < msgLen {
				break
			}
			msg := pending[:msgLen]
			pending = pending[msgLen:]
			if !sawHello {
				if msg[0] != 2 {
					return false, errors.New("route12d: local server did not start with ServerHello")
				}
				if err := validateServerHello(msg, hello, resumeOnly); err != nil {
					return false, err
				}
				sawHello = true
				if !resumeOnly {
					return true, nil
				}
				continue
			}
			if resumeOnly {
				if msg[0] != 4 { // NewSessionTicket is allowed before CCS
					return false, fmt.Errorf("route12d: full handshake message %d rejected in resume-only mode", msg[0])
				}
			}
		}
	}
}

func validateServerHello(msg []byte, hello *clientHello, resumeOnly bool) error {
	if len(msg) < 4 || msg[0] != 2 {
		return errors.New("route12d: invalid ServerHello")
	}
	msgLen := 4 + int(msg[1])<<16 + int(msg[2])<<8 + int(msg[3])
	if msgLen != len(msg) {
		return errors.New("route12d: truncated ServerHello")
	}
	r := &helloReader{b: msg[4:]}
	version, err := r.u16()
	if err != nil || version != 0x0303 {
		return errors.New("route12d: local server did not select TLS 1.2")
	}
	if _, err := r.take(32); err != nil {
		return errBadClientHello
	}
	sidLen, err := r.u8()
	if err != nil || sidLen > 32 {
		return errors.New("route12d: invalid ServerHello SessionID")
	}
	sid, err := r.take(int(sidLen))
	if err != nil {
		return errors.New("route12d: invalid ServerHello SessionID")
	}
	if resumeOnly {
		if len(sid) != 32 || !bytes.Equal(sid, hello.SessionID) {
			return errors.New("route12d: resume-only ServerHello did not echo SessionID")
		}
	}
	suite, err := r.u16()
	if err != nil || (suite >= 0x1301 && suite <= 0x1305) {
		return errors.New("route12d: local server selected TLS 1.3 cipher suite")
	}
	comp, err := r.u8()
	if err != nil || comp != 0 {
		return errors.New("route12d: invalid ServerHello compression")
	}
	ems, alpnH2 := false, false
	if r.remaining() > 0 {
		extTotal, err := r.u16()
		if err != nil || int(extTotal) != r.remaining() {
			return errors.New("route12d: malformed ServerHello extensions")
		}
		for r.remaining() > 0 {
			extType, err := r.u16()
			if err != nil {
				return errBadClientHello
			}
			extLen, err := r.u16()
			if err != nil {
				return errBadClientHello
			}
			data, err := r.take(int(extLen))
			if err != nil {
				return errBadClientHello
			}
			switch extType {
			case 43:
				return errors.New("route12d: ServerHello contains TLS 1.3 supported_versions")
			case 23:
				if len(data) != 0 {
					return errors.New("route12d: malformed extended_master_secret in ServerHello")
				}
				ems = true
			case 16:
				if len(data) < 3 {
					return errors.New("route12d: malformed ALPN in ServerHello")
				}
				listLen := int(binary.BigEndian.Uint16(data[:2]))
				if listLen != len(data)-2 || listLen != 3 || data[2] != 2 ||
					string(data[3:]) != "h2" {
					return errors.New("route12d: local server did not select h2")
				}
				alpnH2 = true
			}
		}
	}
	if !ems {
		return errors.New("route12d: local ServerHello lacks extended_master_secret")
	}
	if !alpnH2 {
		return errors.New("route12d: local ServerHello lacks h2 ALPN")
	}
	return nil
}
