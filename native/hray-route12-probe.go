//go:build android

package libXray

import (
	"context"
	"encoding/json"
	"time"

	"github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/transport/internet"
	"github.com/xtls/xray-core/transport/internet/chimera"
)

// ProbeHrayRoute12 uses the installed Android dialer controller and resolver.
// The caller passes only the generated physical outbound's stream settings.
func ProbeHrayRoute12(address string, port int, streamJSON string) bool {
	if address == "" || port < 1 || port > 65535 {
		return false
	}
	var stream conf.StreamConfig
	if json.Unmarshal([]byte(streamJSON), &stream) != nil {
		return false
	}
	config, err := stream.Build()
	if err != nil {
		return false
	}
	settings, err := internet.ToMemoryStreamConfig(config)
	if err != nil {
		return false
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	return chimera.ProbeRoute12(ctx, net.TCPDestination(net.ParseAddress(address), net.Port(port)), settings)
}
