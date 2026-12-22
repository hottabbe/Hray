package chimera

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/transport/internet"
	"github.com/xtls/xray-core/transport/internet/tls"
	chimerah2 "golang.org/x/net/http2/chimera"
)

const probeSize = 64 * 1024

// ProbeRoute12 checks the physical Route12 path with the same authentication,
// TLS validation and protected sockets as the transport. Each request uses a
// fresh connection, so the control exchange cannot consume the payload budget.
func ProbeRoute12(ctx context.Context, dest xnet.Destination, stream *internet.MemoryStreamConfig) bool {
	cfg, ok := stream.ProtocolSettings.(*Config)
	if !ok || cfg.GetRoute12() == nil || cfg.Validate() != nil {
		return false
	}
	tlsConfig, err := strictTLSConfig(stream)
	if err != nil {
		return false
	}
	authority := requestAuthority(dest, cfg, tlsConfig)
	verifiedTLS := tlsConfig.GetTLSConfig(tls.WithDestination(dest))
	if verifyStrictAuthority(verifiedTLS, authority) != nil {
		return false
	}
	cache := newClientSessions(cfg.Route12, tlsConfig.EnableSessionResumption)
	transport := &chimerah2.Transport{Route12: true, MaxHeaderListSize: uint32(cfg.MaxHeaderBytes)}
	probe := func(path string, inspect func(context.Context, *http.Response) bool) bool {
		dialCtx, stopDial := context.WithTimeout(ctx, 7*time.Second)
		conn, err := dialStrictTLS(dialCtx, dest, cfg, stream, tlsConfig, verifiedTLS, cache)
		stopDial()
		if err != nil {
			return false
		}
		defer conn.Close()
		reqCtx, cancel := context.WithTimeout(ctx, 7*time.Second)
		defer cancel()
		stop := context.AfterFunc(reqCtx, func() { _ = conn.Close() })
		defer stop()
		h2, err := transport.NewClientConn(conn)
		if err != nil {
			return false
		}
		u := url.URL{Scheme: "https", Host: authority, Path: path}
		req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, u.String(), nil)
		if err != nil {
			return false
		}
		applyRequestHeaders(req, cfg)
		req.Header.Set("Accept-Encoding", "identity")
		resp, err := h2.RoundTrip(req)
		if err != nil {
			// A full outer TLS record can already stall before HTTP headers
			// are delivered. The caller has independently confirmed HTTP 204.
			return path == cfg.GetProbe64KPath() && ctx.Err() == nil && reqCtx.Err() == context.DeadlineExceeded
		}
		defer resp.Body.Close()
		return inspect(reqCtx, resp)
	}
	if !probe(cfg.GetProbe204Path(), func(_ context.Context, resp *http.Response) bool {
		return resp.StatusCode == http.StatusNoContent
	}) {
		return false
	}
	return probe(cfg.GetProbe64KPath(), func(reqCtx context.Context, resp *http.Response) bool {
		encoding := resp.Header.Get("Content-Encoding")
		if resp.StatusCode != http.StatusOK || resp.ContentLength != probeSize ||
			(encoding != "" && encoding != "identity") {
			return false
		}
		n, err := io.CopyN(io.Discard, resp.Body, probeSize)
		var timeout net.Error
		return n <= 25*1024 && ctx.Err() == nil && (reqCtx.Err() == context.DeadlineExceeded ||
			errors.Is(err, context.DeadlineExceeded) || errors.As(err, &timeout) && timeout.Timeout())
	})
}
