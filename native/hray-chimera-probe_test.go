package chimera

import (
	"bytes"
	gotls "crypto/tls"
	"encoding/hex"
	"encoding/pem"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/transport/internet/tls"
)

type probeCappedListener struct{ net.Listener }

func (l probeCappedListener) Accept() (net.Conn, error) {
	conn, err := l.Listener.Accept()
	if err != nil {
		return nil, err
	}
	return &probeCappedConn{Conn: conn, remaining: 16 * 1024}, nil
}

type probeCappedConn struct {
	net.Conn
	remaining int
}

// Model a silent per-socket cutoff below TLS, including handshake bytes.
func (c *probeCappedConn) Write(data []byte) (int, error) {
	if c.remaining == 0 {
		return len(data), nil
	}
	n, err := c.Conn.Write(data[:min(len(data), c.remaining)])
	c.remaining -= n
	if err != nil {
		return n, err
	}
	return len(data), nil
}

func TestHrayRoute12AutomaticProbe(t *testing.T) {
	cert, _, pin := route12TestCertificate(t)
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: cert.Certificate[0]})
	for _, tt := range []struct {
		name       string
		token      string
		capped     bool
		resumeOnly bool
		tls13Full  bool
		want       bool
	}{
		{name: "healthy", token: "test-token"},
		{name: "silent cutoff", token: "test-token", capped: true, want: true},
		{name: "unauthorized", token: "invalid-token", capped: true},
		{name: "resume-only cutoff", token: "test-token", capped: true, resumeOnly: true, want: true},
		{name: "tls13-full healthy", token: "test-token", tls13Full: true},
		{name: "tls13-full cutoff", token: "test-token", capped: true, tls13Full: true, want: true},
		{name: "tls13-full unauthorized", token: "invalid-token", capped: true, tls13Full: true},
	} {
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()
			cfg := &Config{Host: "entry.test", Path: "/test/", Token: "test-token"}
			handler := &requestHandler{config: cfg}
			server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if tt.resumeOnly && !r.TLS.DidResume {
					t.Error("probe reached the direct listener without resuming")
				}
				handler.ServeHTTP(w, r)
			}))
			if tt.capped {
				server.Listener = probeCappedListener{server.Listener}
			}
			if tt.tls13Full {
				server.Config.Protocols = new(http.Protocols)
				server.Config.Protocols.SetUnencryptedHTTP2(true)
				server.Listener = newTunnelListener(server.Listener, &gotls.Config{
					Certificates: []gotls.Certificate{cert}, SessionTicketsDisabled: true,
					MinVersion: gotls.VersionTLS13, MaxVersion: gotls.VersionTLS13,
				}, cfg.Host, cfg.Token)
				server.Start()
			} else {
				server.EnableHTTP2 = true
				server.TLS = &gotls.Config{
					Certificates: []gotls.Certificate{cert},
					MinVersion:   gotls.VersionTLS12,
					MaxVersion:   gotls.VersionTLS12,
				}
				server.TLS.SetSessionTicketKeys([][32]byte{{1}})
				server.StartTLS()
			}
			defer server.Close()
			port := server.Listener.Addr().(*net.TCPAddr).Port
			client := transportSettings(false, tt.token, certPEM, nil)
			route := &Route12{Version: 1, Sni: "entry.test", SpkiSha256: []string{pin},
				Key: hex.EncodeToString(bytes.Repeat([]byte{7}, 32))}
			if tt.resumeOnly {
				bootstrap := httptest.NewUnstartedServer(http.NotFoundHandler())
				bootstrap.EnableHTTP2 = true
				bootstrap.TLS = server.TLS.Clone()
				bootstrap.StartTLS()
				defer bootstrap.Close()
				route.Direct = route12DirectResumeOnly
				route.BootstrapPort = uint32(bootstrap.Listener.Addr().(*net.TCPAddr).Port)
			}
			client.ProtocolSettings = &Config{
				Host: net.JoinHostPort("entry.test", strconv.Itoa(port)), Path: cfg.Path, Token: tt.token,
				Route12: route,
			}
			clientTLS := client.SecuritySettings.(*tls.Config)
			clientTLS.ServerName = "entry.test"
			clientTLS.EnableSessionResumption = tt.resumeOnly
			if tt.tls13Full {
				route.Direct = RouteTLS13Full
				clientTLS.MinVersion, clientTLS.MaxVersion = "1.3", "1.3"
				clientTLS.NextProtocol, clientTLS.Fingerprint = nil, ""
			}
			dest := xnet.TCPDestination(xnet.LocalHostIP, xnet.Port(port))
			if got := ProbeRoute12(t.Context(), dest, client); got != tt.want {
				t.Fatalf("ProbeRoute12 = %t, want %t", got, tt.want)
			}
		})
	}
}
