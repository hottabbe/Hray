package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"os/signal"
	"sync"
	"syscall"
	"time"
)

func main() {
	configPath := flag.String("config", "", "path to route12d JSON config")
	checkOnly := flag.Bool("check", false, "validate config and exit")
	flag.Parse()
	if *configPath == "" {
		fmt.Fprintln(os.Stderr, "usage: route12d -config /path/to/config.json [-check]")
		os.Exit(2)
	}
	cfg, err := loadConfig(*configPath)
	if err != nil {
		log.Fatalf("route12d config: %v", err)
	}
	if *checkOnly {
		fmt.Printf("route12d config OK: %d route(s), listen %s\n", len(cfg.routes), cfg.listen)
		return
	}
	ln, err := net.Listen("tcp", cfg.listen)
	if err != nil {
		log.Fatalf("route12d listen: %v", err)
	}
	defer ln.Close()
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	var handlers sync.WaitGroup
	defer handlers.Wait()
	defer stop()
	dispatcher := newDispatcher(cfg)
	log.Printf("route12d listening on %s with %d route(s)", ln.Addr(), len(cfg.routes))
	go func() {
		<-ctx.Done()
		_ = ln.Close()
	}()
	var delay time.Duration
	for {
		conn, err := ln.Accept()
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			if ne, ok := err.(net.Error); ok && ne.Temporary() {
				if delay == 0 {
					delay = 5 * time.Millisecond
				} else {
					delay *= 2
				}
				if delay > time.Second {
					delay = time.Second
				}
				time.Sleep(delay)
				continue
			}
			log.Printf("route12d accept: %v", err)
			return
		}
		delay = 0
		handlers.Go(func() { dispatcher.handleConn(ctx, conn) })
	}
}
