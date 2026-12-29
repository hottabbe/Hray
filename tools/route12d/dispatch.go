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
	"log"
	"net"
	"slices"
	"strings"
	"sync"
	"time"
)

const (
	recordTypeCCS       = 20
	recordTypeHandshake = 22
)

type Dispatcher struct {
	cfg         *runtimeConfig
	now         func() time.Time
	mu          sync.Mutex
	seen        map[int64]map[[32]byte]struct{} // MAC bucket -> hashes of accepted ClientHellos
	slots       chan struct{}
	replayError sync.Once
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

func (d *Dispatcher) admit(route *route, hello *clientHello) (bool, error) {
	if len(hello.SessionID) != 32 {
		return false, nil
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
		return false, nil
	}
	sum := sha256.Sum256(hello.Raw)
	var lockDeadline time.Time
	if d.cfg.replayDir != "" {
		// Count time queued behind this process's other claims as well.
		lockDeadline = time.Now().Add(d.cfg.handshakeTimeout)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	// A tag is accepted only through bucket matched+1. Retire a whole
	// bucket at once instead of scanning every live hash on every dial.
	// Check the time again in case verification straddled a boundary.
	current = d.now().Unix() / route12BucketWindow
	if matched < current-1 || matched > current+1 {
		return false, nil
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
		return false, nil
	}
	if d.cfg.replayDir != "" {
		ok, err := claimReplay(d.cfg.replayDir, matched, replays, sum, lockDeadline)
		if err != nil || !ok {
			return false, err
		}
		// The shared journal lock may have been held across a boundary.
		current = d.now().Unix() / route12BucketWindow
	}
	replays[sum] = struct{}{}
	return matched >= current-1 && matched <= current+1, nil
}

func (d *Dispatcher) handleConn(ctx context.Context, client net.Conn) {
	defer client.Close()
	select {
	case d.slots <- struct{}{}:
		defer func() { <-d.slots }()
	default:
		return
	}
	stopClient := context.AfterFunc(ctx, func() { _ = client.Close() })
	defer stopClient()
	if tcp, ok := client.(*net.TCPConn); ok {
		_ = tcp.SetNoDelay(true)
	}
	_ = client.SetReadDeadline(time.Now().Add(d.cfg.handshakeTimeout))
	prefix, raw, err := readClientHello(client, d.cfg.maxRecords, d.cfg.maxClientHelloBytes, d.cfg.maxMessageBytes)
	if err != nil {
		return
	}
	_ = client.SetReadDeadline(time.Time{})
	// Only a complete, bounded ClientHello can reach this point. Let an
	// explicitly configured default TLS virtual host handle parse errors;
	// never use a partially parsed SNI, route key or private listener.
	hello, err := parseClientHello(raw)
	var rt *route
	if err == nil {
		rt = d.cfg.routes[normalizeSNI(hello.SNI)]
	} else if !d.cfg.fallbackMalformed {
		return
	}
	backend := d.cfg.fallbackTarget
	var gate *responseGate
	if rt != nil {
		backend = rt.target
		admitted, err := d.admit(rt, hello)
		if err != nil {
			// A storage failure is neither a guest nor a confirmed first use.
			d.replayError.Do(func() { log.Printf("route12d: replay journal unavailable: %v", err) })
			return
		}
		if admitted {
			if rt.resumeOnly && len(hello.Ticket) == 0 {
				return
			}
			if rt.tls13Full && !hello.fullTLS13Offer() {
				return
			}
			backend = rt.local
			gate = &responseGate{hello: hello, resumeOnly: rt.resumeOnly, tls13Full: rt.tls13Full}
		}
	} else if backend == "" {
		return
	}
	upstream, err := dialRoute(ctx, backend, d.cfg.dialTimeout)
	if err != nil {
		return
	}
	defer upstream.Close()
	stopUpstream := context.AfterFunc(ctx, func() { _ = upstream.Close() })
	defer stopUpstream()
	if gate != nil {
		deadline := time.Now().Add(d.cfg.serverHelloTimeout)
		_ = upstream.SetReadDeadline(deadline)
		_ = client.SetWriteDeadline(deadline)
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
		_ = client.SetWriteDeadline(time.Time{})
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

// The configured route selects the gate, never the offered TLS versions.
// In TLS 1.3 only the endpoints can check the encrypted extensions.
type responseGate struct {
	hello      *clientHello
	resumeOnly bool
	tls13Full  bool
}

func (g *responseGate) forwardHello(client io.Writer, upstream net.Conn) error {
	const maxFlight = 128 << 10
	parser := serverFlight{tls13Full: g.tls13Full}
	flight := make([]byte, 0, 4096)
	for {
		if len(flight) == maxFlight {
			return errors.New("route12d: local TLS flight exceeds limit")
		}
		flight = slices.Grow(flight, 1)
		n, err := upstream.Read(flight[len(flight):min(cap(flight), maxFlight)])
		if n > 0 {
			flight = flight[:len(flight)+n]
			ready, checkErr := parser.inspect(flight, g.hello, g.resumeOnly)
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

// offset advances only over complete records. pending holds a handshake
// fragment across records, independently of how TCP split the flight.
type serverFlight struct {
	tls13Full bool
	offset    int
	pending   []byte
	sawHello  bool
	sawTicket bool
}

func (s *serverFlight) inspect(wire []byte, hello *clientHello, resumeOnly bool) (bool, error) {
	if hello == nil {
		return false, errors.New("route12d: missing ClientHello")
	}
	for {
		data := wire[s.offset:]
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
		payload := data[5 : 5+n : 5+n]
		s.offset += 5 + n
		if typ == recordTypeCCS {
			if !s.sawHello || len(s.pending) != 0 || len(payload) != 1 || payload[0] != 1 {
				return false, errors.New("route12d: unexpected ChangeCipherSpec")
			}
			return true, nil
		}
		if typ != recordTypeHandshake {
			return false, fmt.Errorf("route12d: unexpected local record type %d before handshake completion", typ)
		}
		if len(s.pending) == 0 {
			s.pending = payload
		} else {
			s.pending = append(s.pending, payload...)
		}
		for len(s.pending) >= 4 {
			msgLen := 4 + int(s.pending[1])<<16 + int(s.pending[2])<<8 + int(s.pending[3])
			if msgLen < 4 || msgLen > 1<<20 {
				return false, errors.New("route12d: invalid local handshake message length")
			}
			if len(s.pending) < msgLen {
				break
			}
			msg := s.pending[:msgLen]
			s.pending = s.pending[msgLen:]
			if !s.sawHello {
				if msg[0] != 2 {
					return false, errors.New("route12d: local server did not start with ServerHello")
				}
				if err := validateServerHello(msg, hello, resumeOnly, s.tls13Full); err != nil {
					return false, err
				}
				if s.tls13Full && len(s.pending) != 0 {
					return false, errors.New("route12d: unexpected plaintext after TLS 1.3 ServerHello")
				}
				s.sawHello = true
				if !resumeOnly {
					return true, nil
				}
				continue
			}
			if msg[0] != 4 { // NewSessionTicket is allowed before CCS
				return false, fmt.Errorf("route12d: full handshake message %d rejected in resume-only mode", msg[0])
			}
			// RFC 5077 §3.3: lifetime hint (4), ticket length (2), ticket.
			if s.sawTicket || len(msg) < 10 || int(binary.BigEndian.Uint16(msg[8:10])) != len(msg)-10 {
				return false, errors.New("route12d: malformed or duplicate NewSessionTicket")
			}
			s.sawTicket = true
		}
	}
}

func validateServerHello(msg []byte, hello *clientHello, resumeOnly, tls13Full bool) error {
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
		return errors.New("route12d: invalid ServerHello legacy_version")
	}
	random, err := r.take(32)
	if err != nil || (tls13Full && bytes.Equal(random, helloRetryRequestRandom[:])) {
		return errors.New("route12d: invalid ServerHello random or unexpected HelloRetryRequest")
	}
	sidLen, err := r.u8()
	if err != nil || sidLen > 32 {
		return errors.New("route12d: invalid ServerHello SessionID")
	}
	sid, err := r.take(int(sidLen))
	if err != nil {
		return errors.New("route12d: invalid ServerHello SessionID")
	}
	if resumeOnly || tls13Full {
		if len(sid) != 32 || !bytes.Equal(sid, hello.SessionID) {
			return errors.New("route12d: ServerHello did not echo SessionID")
		}
	}
	suite, err := r.u16()
	if err != nil || tls13Full != (suite >= 0x1301 && suite <= 0x1305) {
		return errors.New("route12d: wrong cipher suite for local TLS version")
	}
	offered := false
	for c := hello.CipherSuites; len(c) >= 2; c = c[2:] {
		if binary.BigEndian.Uint16(c) == suite {
			offered = true
			break
		}
	}
	if !offered {
		return errors.New("route12d: local cipher suite not offered by client")
	}
	if tls13Full {
		return validateTLS13Selection(r, hello)
	}
	if !hello.EMS || !slices.Contains(hello.ALPN, "h2") ||
		(len(hello.SupportedVersions) > 0 && !slices.Contains(hello.SupportedVersions, uint16(0x0303))) {
		return errors.New("route12d: local TLS parameters not offered by client")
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
		seen := make(map[uint16]bool)
		for r.remaining() > 0 {
			extType, err := r.u16()
			if err != nil || seen[extType] {
				return errors.New("route12d: malformed or duplicate ServerHello extension")
			}
			seen[extType] = true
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
