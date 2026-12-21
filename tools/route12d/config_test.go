package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func intPtr(v int) *int { return &v }

func TestFallbackCertSelection(t *testing.T) {
	const key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
	base := Config{
		Listen:      "127.0.0.1:443",
		FallbackSNI: "site.test",
		Routes: []RouteConfig{{
			SNI: "site.test", Target: "192.0.2.10:443",
			Local: "127.0.0.1:18443", Key: key,
		}},
	}
	for _, tc := range []struct {
		name      string
		value     *int
		malformed bool
		want      string
	}{
		{"omitted", nil, false, "192.0.2.10:443"},
		{"explicit-direct", intPtr(1), false, "192.0.2.10:443"},
		{"local-nginx", intPtr(0), false, "127.0.0.1:18443"},
		{"local-nginx-malformed", intPtr(0), true, "127.0.0.1:18443"},
		{"direct-malformed", intPtr(1), true, "192.0.2.10:443"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			c := base
			c.FallbackCert = tc.value
			c.FallbackMalformed = tc.malformed
			rc, err := buildRuntimeConfig(c)
			if err != nil {
				t.Fatal(err)
			}
			if rc.fallbackTarget != tc.want {
				t.Fatalf("fallbackTarget = %q, want %q", rc.fallbackTarget, tc.want)
			}
			if rc.fallbackMalformed != tc.malformed {
				t.Fatalf("fallbackMalformed = %v, want %v", rc.fallbackMalformed, tc.malformed)
			}
		})
	}
}

func TestFallbackCertValidation(t *testing.T) {
	const key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
	base := Config{
		Listen:      "127.0.0.1:443",
		FallbackSNI: "site.test",
		Routes: []RouteConfig{{
			SNI: "site.test", Target: "192.0.2.10:443",
			Local: "127.0.0.1:18443", Key: key,
		}},
	}
	for _, bad := range []int{-1, 2, 42} {
		c := base
		c.FallbackCert = intPtr(bad)
		if _, err := buildRuntimeConfig(c); err == nil {
			t.Fatalf("fallback_cert=%d accepted", bad)
		}
	}
	c := base
	c.FallbackSNI = ""
	c.FallbackCert = intPtr(0)
	if _, err := buildRuntimeConfig(c); err == nil {
		t.Fatal("fallback_cert=0 accepted without fallbackSni")
	}
	for _, value := range []*int{nil, intPtr(1)} {
		c = base
		c.FallbackSNI = ""
		c.FallbackCert = value
		if _, err := buildRuntimeConfig(c); err != nil {
			t.Fatalf("missing fallback route rejected in direct mode: %v", err)
		}
	}
}

func TestLoadConfigFallbackCertJSON(t *testing.T) {
	const key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
	dir := t.TempDir()
	write := func(name string, extra map[string]any) string {
		cfg := map[string]any{
			"listen":      "127.0.0.1:443",
			"fallbackSni": "site.test",
			"routes": []map[string]any{{
				"sni": "site.test", "target": "192.0.2.10:443",
				"local": "127.0.0.1:18443", "key": key,
			}},
		}
		for k, v := range extra {
			cfg[k] = v
		}
		data, err := json.Marshal(cfg)
		if err != nil {
			t.Fatal(err)
		}
		path := filepath.Join(dir, name+".json")
		if err := os.WriteFile(path, data, 0o600); err != nil {
			t.Fatal(err)
		}
		return path
	}
	for _, tc := range []struct {
		name  string
		extra map[string]any
		want  string
	}{
		{"omitted", nil, "192.0.2.10:443"},
		{"one", map[string]any{"fallback_cert": 1}, "192.0.2.10:443"},
		{"zero", map[string]any{"fallback_cert": 0}, "127.0.0.1:18443"},
		{"null", map[string]any{"fallback_cert": nil}, "192.0.2.10:443"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			rc, err := loadConfig(write(tc.name, tc.extra))
			if err != nil {
				t.Fatal(err)
			}
			if rc.fallbackTarget != tc.want {
				t.Fatalf("fallbackTarget = %q, want %q", rc.fallbackTarget, tc.want)
			}
		})
	}
	for _, tc := range []struct {
		name  string
		value any
	}{
		{"two", 2},
		{"negative", -1},
		{"string", "0"},
		{"bool", false},
	} {
		t.Run("invalid-"+tc.name, func(t *testing.T) {
			if _, err := loadConfig(write("invalid-"+tc.name, map[string]any{"fallback_cert": tc.value})); err == nil {
				t.Fatalf("invalid fallback_cert decoded: %#v", tc.value)
			}
		})
	}
}
