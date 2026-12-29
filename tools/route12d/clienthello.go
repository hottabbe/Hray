package main

import (
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"slices"
	"strings"
)

var errBadClientHello = errors.New("route12d: invalid or unsupported ClientHello")

type clientHello struct {
	Raw               []byte
	LegacyVersion     uint16
	SessionID         []byte
	SessionIDOffset   int
	CipherSuites      []byte
	SNI               string
	ALPN              []string
	Ticket            []byte
	EMS               bool
	SupportedVersions []uint16
	KeyShare          []byte
	HasPSK            bool
}

type helloReader struct {
	b   []byte
	off int
}

func (r *helloReader) remaining() int { return len(r.b) - r.off }

func (r *helloReader) take(n int) ([]byte, error) {
	if n < 0 || n > r.remaining() {
		return nil, errBadClientHello
	}
	v := r.b[r.off : r.off+n]
	r.off += n
	return v, nil
}

func (r *helloReader) u8() (uint8, error) {
	v, err := r.take(1)
	if err != nil {
		return 0, err
	}
	return v[0], nil
}

func (r *helloReader) u16() (uint16, error) {
	v, err := r.take(2)
	if err != nil {
		return 0, err
	}
	return binary.BigEndian.Uint16(v), nil
}

func validRouteSNI(name string) bool {
	if len(name) == 0 || len(name) > 253 || strings.HasSuffix(name, ".") ||
		strings.ContainsAny(name, " \t\r\n\x00/:*") || net.ParseIP(name) != nil {
		return false
	}
	allNumeric := true
	for _, label := range strings.Split(name, ".") {
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for i := 0; i < len(label); i++ {
			c := label[i]
			if (c < 'a' || c > 'z') && (c < 'A' || c > 'Z') && (c < '0' || c > '9') && c != '-' {
				return false
			}
			if c < '0' || c > '9' {
				allNumeric = false
			}
		}
	}
	return !allNumeric
}

// The dispatcher owns raw for the entire handshake. The returned fields are
// read-only views; do not modify them or append into the forwarded prefix.
func parseClientHello(raw []byte) (*clientHello, error) {
	if len(raw) < 4 || raw[0] != 1 {
		return nil, errBadClientHello
	}
	msgLen := 4 + int(raw[1])<<16 + int(raw[2])<<8 + int(raw[3])
	if msgLen != len(raw) {
		return nil, errBadClientHello
	}
	r := &helloReader{b: raw[4:]}
	version, err := r.u16()
	if err != nil || version != 0x0303 {
		return nil, errBadClientHello
	}
	// The fixed ClientHello layout up to SessionID is 2 + 32 + 1 bytes.
	if _, err := r.take(32); err != nil {
		return nil, errBadClientHello
	}
	sidLen, err := r.u8()
	if err != nil || sidLen > 32 {
		return nil, errBadClientHello
	}
	sidOffset := 4 + r.off
	sid, err := r.take(int(sidLen))
	if err != nil {
		return nil, errBadClientHello
	}
	cipherLen, err := r.u16()
	if err != nil || cipherLen == 0 || cipherLen%2 != 0 {
		return nil, errBadClientHello
	}
	suites, err := r.take(int(cipherLen))
	if err != nil {
		return nil, errBadClientHello
	}
	compLen, err := r.u8()
	if err != nil || compLen == 0 {
		return nil, errBadClientHello
	}
	comp, err := r.take(int(compLen))
	if err != nil || !bytes.Contains(comp, []byte{0}) {
		return nil, errBadClientHello
	}
	hello := &clientHello{
		Raw:             raw,
		LegacyVersion:   version,
		SessionID:       sid,
		SessionIDOffset: sidOffset,
		CipherSuites:    suites,
	}
	if r.remaining() == 0 {
		return hello, nil
	}
	extTotal, err := r.u16()
	if err != nil || int(extTotal) != r.remaining() {
		return nil, errBadClientHello
	}
	seen := make(map[uint16]bool)
	sniCount := 0
	for r.remaining() > 0 {
		extType, err := r.u16()
		if err != nil {
			return nil, errBadClientHello
		}
		extLen, err := r.u16()
		if err != nil {
			return nil, errBadClientHello
		}
		data, err := r.take(int(extLen))
		if err != nil {
			return nil, errBadClientHello
		}
		if seen[extType] {
			return nil, errBadClientHello
		}
		seen[extType] = true
		switch extType {
		case 0: // server_name
			if len(data) < 2 {
				return nil, errBadClientHello
			}
			listLen := int(binary.BigEndian.Uint16(data[:2]))
			if listLen != len(data)-2 {
				return nil, errBadClientHello
			}
			er := &helloReader{b: data[2:]}
			for er.remaining() > 0 {
				nameType, err := er.u8()
				if err != nil {
					return nil, errBadClientHello
				}
				nameLen, err := er.u16()
				if err != nil {
					return nil, errBadClientHello
				}
				name, err := er.take(int(nameLen))
				if err != nil {
					return nil, errBadClientHello
				}
				if nameType == 0 {
					sniCount++
					if sniCount != 1 || !validRouteSNI(string(name)) {
						return nil, errBadClientHello
					}
					hello.SNI = string(name)
				}
			}
			if sniCount != 1 {
				return nil, errBadClientHello
			}
		case 16: // ALPN
			if len(data) < 2 {
				return nil, errBadClientHello
			}
			listLen := int(binary.BigEndian.Uint16(data[:2]))
			if listLen != len(data)-2 || listLen == 0 {
				return nil, errBadClientHello
			}
			er := &helloReader{b: data[2:]}
			for er.remaining() > 0 {
				n, err := er.u8()
				if err != nil || n == 0 {
					return nil, errBadClientHello
				}
				proto, err := er.take(int(n))
				if err != nil {
					return nil, errBadClientHello
				}
				hello.ALPN = append(hello.ALPN, string(proto))
			}
		case 23: // extended_master_secret
			if len(data) != 0 {
				return nil, errBadClientHello
			}
			hello.EMS = true
		case 35: // session_ticket
			hello.Ticket = data
		case 41, 42: // pre_shared_key, early_data
			hello.HasPSK = true
		case 51: // key_share; an opaque view until a TLS 1.3 route is authenticated
			hello.KeyShare = data
		case 43: // supported_versions
			if len(data) < 3 {
				return nil, errBadClientHello
			}
			listLen := int(data[0])
			if listLen != len(data)-1 || listLen%2 != 0 {
				return nil, errBadClientHello
			}
			for i := 1; i < len(data); i += 2 {
				hello.SupportedVersions = append(hello.SupportedVersions, binary.BigEndian.Uint16(data[i:i+2]))
			}
		}
	}
	// server_name is optional. A present but malformed extension was
	// rejected above; absence may use the configured public fallback.
	return hello, nil
}

// readClientHello reads complete TLS handshake records until the first
// ClientHello message is complete. It returns every byte read (including any
// trailing bytes in the last record) so the exact stream can be forwarded once.
func readClientHello(r io.Reader, maxRecords, maxPrefix, maxMessage int) ([]byte, []byte, error) {
	if maxRecords <= 0 || maxPrefix <= 0 || maxMessage <= 0 {
		return nil, nil, errBadClientHello
	}
	var prefix, message []byte
	var header [5]byte
	for records := 0; records < maxRecords; records++ {
		if _, err := io.ReadFull(r, header[:]); err != nil {
			return nil, nil, err
		}
		if header[0] != 22 || header[1] != 3 || header[2] < 1 || header[2] > 3 {
			return nil, nil, errBadClientHello
		}
		length := int(binary.BigEndian.Uint16(header[3:5]))
		if length == 0 || length > 16384 || len(prefix)+5+length > maxPrefix {
			return nil, nil, errBadClientHello
		}
		prefix = slices.Grow(prefix, len(header)+length)
		prefix = append(prefix, header[:]...)
		start := len(prefix)
		prefix = prefix[:start+length]
		payload := prefix[start:]
		if _, err := io.ReadFull(r, payload); err != nil {
			return nil, nil, err
		}
		if records == 0 {
			// A single record needs no reassembly. Limit capacity so appending
			// a later fragment cannot overwrite the next TLS record header.
			message = payload[:length:length]
		} else {
			message = append(message, payload...)
		}
		if len(message) < 4 {
			continue
		}
		if message[0] != 1 {
			return nil, nil, errBadClientHello
		}
		msgLen := 4 + int(message[1])<<16 + int(message[2])<<8 + int(message[3])
		if msgLen > maxMessage || msgLen < 4 {
			return nil, nil, errBadClientHello
		}
		if len(message) >= msgLen {
			return prefix, message[:msgLen:msgLen], nil
		}
	}
	return nil, nil, fmt.Errorf("%w: too many TLS records before ClientHello", errBadClientHello)
}
