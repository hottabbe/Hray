package main

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"strings"
	"time"
)

const (
	route12Label        = "Hray/route12/v1\x00"
	route12BucketWindow = 30
)

type Config struct {
	Listen              string        `json:"listen"`
	FallbackSNI         string        `json:"fallbackSni"`
	FallbackCert        *int          `json:"fallback_cert"`
	FallbackMalformed   bool          `json:"fallbackMalformed"`
	ReplayDir           string        `json:"replayDir"`
	HandshakeTimeout    string        `json:"handshakeTimeout"`
	DialTimeout         string        `json:"dialTimeout"`
	ServerHelloTimeout  string        `json:"serverHelloTimeout"`
	MaxRecords          int           `json:"maxRecords"`
	MaxClientHelloBytes int           `json:"maxClientHelloBytes"`
	MaxMessageBytes     int           `json:"maxMessageBytes"`
	MaxPending          int           `json:"maxPending"`
	Routes              []RouteConfig `json:"routes"`
}

type RouteConfig struct {
	SNI    string `json:"sni"`
	Target string `json:"target"`
	Local  string `json:"local"`
	Key    string `json:"key"`
	Direct string `json:"direct"`
}

type runtimeConfig struct {
	listen              string
	fallbackTarget      string
	fallbackMalformed   bool
	replayDir           string
	handshakeTimeout    time.Duration
	dialTimeout         time.Duration
	serverHelloTimeout  time.Duration
	maxRecords          int
	maxClientHelloBytes int
	maxMessageBytes     int
	maxPending          int
	routes              map[string]*route
}

type route struct {
	sni        string
	key        []byte
	target     string
	local      string
	resumeOnly bool
	tls13Full  bool
}

func decodeKey32(value string) ([]byte, error) {
	if len(value) == 64 {
		if b, err := hex.DecodeString(value); err == nil && len(b) == 32 {
			return b, nil
		}
	}
	for _, enc := range []*base64.Encoding{
		base64.RawURLEncoding, base64.URLEncoding, base64.RawStdEncoding, base64.StdEncoding,
	} {
		if b, err := enc.DecodeString(value); err == nil && len(b) == 32 {
			return b, nil
		}
	}
	return nil, errors.New("key must encode 32 bytes (base64url or hex)")
}

func parseDuration(name, value string, fallback time.Duration) (time.Duration, error) {
	if value == "" {
		return fallback, nil
	}
	d, err := time.ParseDuration(value)
	if err != nil || d <= 0 {
		return 0, fmt.Errorf("%s: invalid duration %q", name, value)
	}
	return d, nil
}

func validateAddress(name, value string, allowUnix bool) error {
	if value == "" {
		return fmt.Errorf("%s is required", name)
	}
	if allowUnix && strings.HasPrefix(value, "unix:") {
		if len(value) <= len("unix:") {
			return fmt.Errorf("%s: empty unix socket path", name)
		}
		return nil
	}
	host, port, err := net.SplitHostPort(value)
	if err != nil || host == "" || port == "" {
		return fmt.Errorf("%s: expected host:port", name)
	}
	if _, err := net.LookupPort("tcp", port); err != nil {
		return fmt.Errorf("%s: invalid port %q", name, port)
	}
	return nil
}

func loadConfig(path string) (*runtimeConfig, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var c Config
	dec := json.NewDecoder(strings.NewReader(string(data)))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&c); err != nil {
		return nil, err
	}
	return buildRuntimeConfig(c)
}

func buildRuntimeConfig(c Config) (*runtimeConfig, error) {
	rc := &runtimeConfig{
		listen:              c.Listen,
		handshakeTimeout:    2 * time.Second,
		dialTimeout:         2 * time.Second,
		serverHelloTimeout:  5 * time.Second,
		maxRecords:          16,
		maxClientHelloBytes: 84 << 10,
		maxMessageBytes:     65536,
		maxPending:          256,
		routes:              make(map[string]*route),
	}
	if err := validateAddress("listen", c.Listen, false); err != nil {
		return nil, err
	}
	if c.ReplayDir != "" {
		if err := checkReplayDir(c.ReplayDir); err != nil {
			return nil, fmt.Errorf("replayDir: %w", err)
		}
		rc.replayDir = c.ReplayDir
	}
	var err error
	if rc.handshakeTimeout, err = parseDuration("handshakeTimeout", c.HandshakeTimeout, rc.handshakeTimeout); err != nil {
		return nil, err
	}
	if rc.dialTimeout, err = parseDuration("dialTimeout", c.DialTimeout, rc.dialTimeout); err != nil {
		return nil, err
	}
	if rc.serverHelloTimeout, err = parseDuration("serverHelloTimeout", c.ServerHelloTimeout, rc.serverHelloTimeout); err != nil {
		return nil, err
	}
	if c.MaxRecords != 0 {
		if c.MaxRecords < 1 || c.MaxRecords > 64 {
			return nil, errors.New("maxRecords must be between 1 and 64")
		}
		rc.maxRecords = c.MaxRecords
	}
	if c.MaxClientHelloBytes != 0 {
		if c.MaxClientHelloBytes < 1024 || c.MaxClientHelloBytes > 1<<20 {
			return nil, errors.New("maxClientHelloBytes must be between 1024 and 1048576")
		}
		rc.maxClientHelloBytes = c.MaxClientHelloBytes
	}
	if c.MaxMessageBytes != 0 {
		if c.MaxMessageBytes < 1024 || c.MaxMessageBytes > 1<<20 {
			return nil, errors.New("maxMessageBytes must be between 1024 and 1048576")
		}
		rc.maxMessageBytes = c.MaxMessageBytes
	}
	if c.MaxPending != 0 {
		if c.MaxPending < 1 || c.MaxPending > 65536 {
			return nil, errors.New("maxPending must be between 1 and 65536")
		}
		rc.maxPending = c.MaxPending
	}
	if len(c.Routes) == 0 {
		return nil, errors.New("routes must not be empty")
	}
	for i, entry := range c.Routes {
		if !validRouteSNI(entry.SNI) {
			return nil, fmt.Errorf("routes[%d]: invalid sni", i)
		}
		lower := strings.ToLower(entry.SNI)
		if _, exists := rc.routes[lower]; exists {
			return nil, fmt.Errorf("routes[%d]: duplicate sni %q", i, entry.SNI)
		}
		if err := validateAddress(fmt.Sprintf("routes[%d].target", i), entry.Target, false); err != nil {
			return nil, err
		}
		if err := validateAddress(fmt.Sprintf("routes[%d].local", i), entry.Local, true); err != nil {
			return nil, err
		}
		key, err := decodeKey32(entry.Key)
		if err != nil {
			return nil, fmt.Errorf("routes[%d].key: %w", i, err)
		}
		switch entry.Direct {
		case "", "full-or-resume", "resume-only", "tls13-full":
		default:
			return nil, fmt.Errorf("routes[%d].direct: unsupported value %q", i, entry.Direct)
		}
		rc.routes[lower] = &route{
			sni:        entry.SNI,
			key:        key,
			target:     entry.Target,
			local:      entry.Local,
			resumeOnly: entry.Direct == "resume-only",
			tls13Full:  entry.Direct == "tls13-full",
		}
	}
	fallbackViaNginx := false
	if c.FallbackCert != nil {
		switch *c.FallbackCert {
		case 0:
			fallbackViaNginx = true
		case 1:
		default:
			return nil, fmt.Errorf("fallback_cert: unsupported value %d (want 0 or 1)", *c.FallbackCert)
		}
	}
	if fallbackViaNginx && c.FallbackSNI == "" {
		return nil, errors.New("fallback_cert=0 requires fallbackSni")
	}
	if c.FallbackSNI != "" {
		fallback := rc.routes[normalizeSNI(c.FallbackSNI)]
		if fallback == nil {
			return nil, errors.New("fallbackSni must name a configured route")
		}
		// With fallback_cert omitted or 1, only the public target is eligible.
		// With fallback_cert=0, unmatched/malformed traffic terminates at the
		// route's local Nginx listener instead.
		if fallbackViaNginx {
			if fallback.tls13Full {
				return nil, errors.New("fallback_cert=0 requires a separate public TLS listener")
			}
			rc.fallbackTarget = fallback.local
		} else {
			rc.fallbackTarget = fallback.target
		}
	}
	if c.FallbackMalformed {
		if rc.fallbackTarget == "" {
			return nil, errors.New("fallbackMalformed requires fallbackSni")
		}
		rc.fallbackMalformed = true
	}
	return rc, nil
}

func dialRoute(ctx context.Context, networkAddr string, timeout time.Duration) (net.Conn, error) {
	d := net.Dialer{Timeout: timeout}
	if strings.HasPrefix(networkAddr, "unix:") {
		return d.DialContext(ctx, "unix", strings.TrimPrefix(networkAddr, "unix:"))
	}
	return d.DialContext(ctx, "tcp", networkAddr)
}
