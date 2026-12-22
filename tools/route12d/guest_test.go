package main

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

// Compare the same HTTPS request directly and through the public TCP branch.
// Only the loopback origin has the TLS key and decides which hosts it serves.
func TestGuestHTTPSPassthrough(t *testing.T) {
	const site = "site.example.com"
	origin := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Host != site {
			w.WriteHeader(http.StatusNotFound)
		}
		fmt.Fprintf(w, "%s sni=%q host=%q", r.Proto, r.TLS.ServerName, r.Host)
	}))
	origin.EnableHTTP2 = true
	origin.TLS = &tls.Config{NextProtos: []string{"h2", "http/1.1"}}
	origin.StartTLS()
	defer origin.Close()
	roots := x509.NewCertPool()
	roots.AddCert(origin.Certificate())

	cfg, err := buildRuntimeConfig(Config{
		Listen: "127.0.0.1:0", FallbackSNI: site,
		Routes: []RouteConfig{{
			SNI: site, Target: origin.Listener.Addr().String(),
			Local: "127.0.0.1:0", Key: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
		}},
	})
	if err != nil {
		t.Fatal(err)
	}
	d := newDispatcher(cfg)

	type reply struct {
		status int
		body   string
	}
	for _, alpn := range []string{"http/1.1", "h2"} {
		var protocols http.Protocols
		protocols.SetHTTP1(alpn == "http/1.1")
		protocols.SetHTTP2(alpn == "h2")
		for _, tc := range []struct {
			name, serverName, host string
			status                 int
		}{
			{"site", site, site, 200},
			{"other-authority", site, "entry.test", 404},
			{"unknown-sni", "other.example.com", site, 200},
			{"no-sni", "127.0.0.1", "127.0.0.1", 404},
		} {
			t.Run(alpn+"/"+tc.name, func(t *testing.T) {
				tickets := tls.NewLRUClientSessionCache(1)
				get := func(via *Dispatcher, cache tls.ClientSessionCache, resume bool) reply {
					t.Helper()
					tr := &http.Transport{Protocols: &protocols, TLSClientConfig: &tls.Config{
						RootCAs: roots, ServerName: tc.serverName, NextProtos: []string{alpn},
						MinVersion: tls.VersionTLS12, MaxVersion: tls.VersionTLS12,
						ClientSessionCache: cache,
					}}
					if via != nil {
						conn := runDispatcherClient(t, via, nil)
						defer conn.Close()
						tr.DialContext = func(context.Context, string, string) (net.Conn, error) {
							return conn, nil
						}
					}
					defer tr.CloseIdleConnections()
					req, err := http.NewRequestWithContext(t.Context(), http.MethodGet, origin.URL, nil)
					if err != nil {
						t.Fatal(err)
					}
					req.Host = tc.host
					client := http.Client{Transport: tr, Timeout: 4 * time.Second}
					resp, err := client.Do(req)
					if err != nil {
						t.Fatal(err)
					}
					defer resp.Body.Close()
					state := resp.TLS
					if state.NegotiatedProtocol != alpn || state.DidResume != resume ||
						!state.PeerCertificates[0].Equal(origin.Certificate()) {
						t.Fatalf("unexpected TLS identity or negotiation: ALPN=%q resumed=%t", state.NegotiatedProtocol, state.DidResume)
					}
					body, err := io.ReadAll(resp.Body)
					if err != nil {
						t.Fatal(err)
					}
					return reply{resp.StatusCode, string(body)}
				}
				direct := get(nil, tickets, false)
				full := get(d, nil, false)
				// Resume a session established directly with the origin on a fresh TCP connection.
				resumed := get(d, tickets, true)
				if direct.status != tc.status || full != direct || resumed != direct {
					t.Fatalf("direct=%+v full=%+v resumed=%+v", direct, full, resumed)
				}
			})
		}
	}
}
