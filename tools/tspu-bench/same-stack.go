// Same-stack HTTPS control for the loopback benchmark.
package main

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"os"
	"time"

	xraytls "github.com/xtls/xray-core/transport/internet/tls"
	chimerah2 "golang.org/x/net/http2/chimera"
)

func main() {
	caPath := flag.String("ca", "", "PEM certificate for the local fixture")
	flag.Parse()
	ca, err := os.ReadFile(*caPath)
	if err != nil {
		log.Fatal(err)
	}
	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM(ca) {
		log.Fatal("fixture certificate is missing")
	}
	proxy := &httputil.ReverseProxy{
		Rewrite: func(req *httputil.ProxyRequest) {
			req.Out.URL.Scheme = "https"
			req.Out.URL.Host = "localhost:18443"
			req.Out.Host = "localhost"
		},
		Transport: &chimerah2.Transport{
			IdleConnTimeout: 120 * time.Second,
			DialTLSContext: func(ctx context.Context, _, _ string, _ *tls.Config) (net.Conn, error) {
				raw, err := (&net.Dialer{}).DialContext(ctx, "tcp4", "127.0.0.1:18443")
				if err != nil {
					return nil, err
				}
				conn := xraytls.UClient(raw, &tls.Config{
					RootCAs: roots, ServerName: "localhost", NextProtos: []string{"h2"},
					MinVersion: tls.VersionTLS12, MaxVersion: tls.VersionTLS12,
				}, xraytls.GetFingerprint("yandex")).(*xraytls.UConn)
				if err := conn.HandshakeContext(ctx); err != nil {
					raw.Close()
					return nil, err
				}
				state := conn.ConnectionState()
				if state.Version != tls.VersionTLS12 || state.NegotiatedProtocol != "h2" {
					raw.Close()
					return nil, fmt.Errorf("fixture must negotiate TLS 1.2 and h2")
				}
				return conn, nil
			},
		},
	}
	protocols := new(http.Protocols)
	protocols.SetUnencryptedHTTP2(true)
	server := http.Server{
		Addr: "127.0.0.1:18447", Handler: proxy, Protocols: protocols,
		ReadHeaderTimeout: 5 * time.Second,
	}
	log.Fatal(server.ListenAndServe())
}
