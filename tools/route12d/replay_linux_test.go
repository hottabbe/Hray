package main

import (
	"errors"
	"os"
	"path/filepath"
	"sync"
	"syscall"
	"testing"
	"time"
)

func replayConfig(t *testing.T) *runtimeConfig {
	t.Helper()
	dir := t.TempDir()
	if err := os.Chmod(dir, 0700); err != nil {
		t.Fatal(err)
	}
	cfg, err := buildRuntimeConfig(Config{
		Listen: "127.0.0.1:0", ReplayDir: dir,
		Routes: []RouteConfig{{
			SNI: "site.test", Target: "127.0.0.1:0", Local: "127.0.0.1:0",
			Key: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
		}},
	})
	if err != nil {
		t.Fatal(err)
	}
	return cfg
}

func TestSharedReplayJournal(t *testing.T) {
	cfg := replayConfig(t)
	rt := cfg.routes["site.test"]
	now := time.Unix(200*route12BucketWindow, 0)
	start := func() *Dispatcher {
		d := newDispatcher(cfg)
		d.now = func() time.Time { return now }
		return d
	}
	guest, err := parseClientHello(testHello(t, rt.sni, make([]byte, 32), true, nil)[5:])
	if err != nil || admits(t, start(), rt, guest) {
		t.Fatalf("ordinary ClientHello: %v", err)
	}
	if files, err := os.ReadDir(cfg.replayDir); err != nil || len(files) != 0 {
		t.Fatal("guest traffic touched the journal")
	}

	signed := signedTestHello(t, rt, 200, nil)
	var wg sync.WaitGroup
	accepted := make(chan bool, 16)
	for range cap(accepted) {
		// Independent dispatchers have no shared mutex or in-memory index.
		d := start()
		wg.Go(func() { accepted <- admits(t, d, rt, signed) })
	}
	wg.Wait()
	close(accepted)
	count := 0
	for ok := range accepted {
		if ok {
			count++
		}
	}
	if count != 1 || admits(t, start(), rt, signed) {
		t.Fatalf("accepted %d concurrent copies or lost state on restart", count)
	}

	a, b := start(), start()
	next := signedTestHello(t, rt, 200, []byte("second"))
	if admits(t, a, rt, signed) || !admits(t, b, rt, next) || admits(t, a, rt, next) {
		t.Fatal("dispatcher missed a peer's append")
	}
	previous := signedTestHello(t, rt, 199, nil)
	future := signedTestHello(t, rt, 201, nil)
	if !admits(t, a, rt, previous) || !admits(t, b, rt, future) {
		t.Fatal("failed to accept valid neighboring buckets")
	}
	now = now.Add(30 * time.Second)
	if !admits(t, a, rt, signedTestHello(t, rt, 202, nil)) ||
		admits(t, start(), rt, signed) || admits(t, start(), rt, future) {
		t.Fatal("rotation lost an active bucket")
	}
	if files, err := os.ReadDir(cfg.replayDir); err != nil || len(files) != 3 {
		t.Fatal("rotation did not reuse the expired slot")
	}
}

func TestReplayJournalFailsClosed(t *testing.T) {
	cfg := replayConfig(t)
	rt := cfg.routes["site.test"]
	const bucket = 200
	d := newDispatcher(cfg)
	d.now = func() time.Time { return time.Unix(bucket*route12BucketWindow, 0) }
	hello := signedTestHello(t, rt, bucket, nil)
	if !admits(t, d, rt, hello) {
		t.Fatal("first use rejected")
	}
	files, err := os.ReadDir(cfg.replayDir)
	if err != nil || len(files) != 1 {
		t.Fatal("missing replay journal")
	}
	name := filepath.Join(cfg.replayDir, files[0].Name())
	info, err := os.Stat(name)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Truncate(name, info.Size()-1); err != nil {
		t.Fatal(err)
	}
	restarted := newDispatcher(cfg)
	restarted.now = d.now
	if ok, err := restarted.admit(rt, hello); ok || err == nil {
		t.Fatal("partially written journal was trusted")
	}
	if err := os.Chmod(cfg.replayDir, 0755); err != nil {
		t.Fatal(err)
	}
	if err := checkReplayDir(cfg.replayDir); err == nil {
		t.Fatal("accepted a non-private directory")
	}
}

func TestReplayLockTimeout(t *testing.T) {
	cfg := replayConfig(t)
	cfg.handshakeTimeout = 20 * time.Millisecond
	rt := cfg.routes["site.test"]
	d := newDispatcher(cfg)
	d.now = func() time.Time { return time.Unix(200*route12BucketWindow, 0) }
	if !admits(t, d, rt, signedTestHello(t, rt, 200, nil)) {
		t.Fatal("first use rejected")
	}
	files, err := os.ReadDir(cfg.replayDir)
	if err != nil || len(files) != 1 {
		t.Fatal("missing replay journal")
	}
	f, err := os.Open(filepath.Join(cfg.replayDir, files[0].Name()))
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		t.Fatal(err)
	}
	fresh := signedTestHello(t, rt, 200, []byte("fresh"))
	if ok, err := d.admit(rt, fresh); ok || !errors.Is(err, os.ErrDeadlineExceeded) {
		t.Fatalf("busy journal: admitted=%v, err=%v", ok, err)
	}
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_UN); err != nil {
		t.Fatal(err)
	}
	if !admits(t, d, rt, fresh) {
		t.Fatal("failed claim consumed the tag")
	}
}
