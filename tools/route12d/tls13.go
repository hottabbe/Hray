package main

import (
	"crypto/tls"
	"encoding/binary"
	"errors"
)

// RFC 8446 §4.1.3: HelloRetryRequest would need a second ClientHello.
var helloRetryRequestRandom = [32]byte{
	0xcf, 0x21, 0xad, 0x74, 0xe5, 0x9a, 0x61, 0x11, 0xbe, 0x1d, 0x8c, 0x02, 0x1e, 0x65, 0xb8, 0x91,
	0xc2, 0xa2, 0x11, 0x16, 0x7a, 0xbb, 0x8c, 0x5e, 0x07, 0x9e, 0x09, 0xe2, 0xc8, 0xa8, 0x33, 0x9c,
}

// The dedicated client sends exactly one X25519 key share and no PSK.
// Browser offers on the TLS 1.2 routes may also advertise TLS 1.3.
func (h *clientHello) fullTLS13Offer() bool {
	return len(h.SupportedVersions) == 1 && h.SupportedVersions[0] == tls.VersionTLS13 &&
		len(h.ALPN) == 0 && !h.HasPSK && h.Ticket == nil &&
		len(h.KeyShare) == 38 && binary.BigEndian.Uint16(h.KeyShare) == 36 &&
		tunnelShare(h.KeyShare[2:])
}

func tunnelShare(data []byte) bool {
	return len(data) == 36 && binary.BigEndian.Uint16(data) == uint16(tls.X25519) &&
		binary.BigEndian.Uint16(data[2:]) == 32
}

// Only supported_versions and key_share belong in this full ServerHello.
// No HelloRetryRequest, PSK selection or fallback to TLS 1.2 is allowed.
func validateTLS13Selection(r *helloReader, hello *clientHello) error {
	invalid := errors.New("route12d: invalid full TLS 1.3 negotiation")
	comp, err := r.u8()
	if err != nil || comp != 0 || !hello.fullTLS13Offer() {
		return invalid
	}
	size, err := r.u16()
	if err != nil || int(size) != r.remaining() {
		return invalid
	}
	version, share := false, false
	for r.remaining() > 0 {
		kind, err := r.u16()
		if err != nil {
			return invalid
		}
		n, err := r.u16()
		if err != nil {
			return invalid
		}
		data, err := r.take(int(n))
		if err != nil {
			return invalid
		}
		switch {
		case kind == 43 && !version && len(data) == 2 && binary.BigEndian.Uint16(data) == tls.VersionTLS13:
			version = true
		case kind == 51 && !share && tunnelShare(data):
			share = true
		default:
			return invalid
		}
	}
	if !version || !share {
		return invalid
	}
	return nil
}
