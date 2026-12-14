// Command downlink-limit models a server-to-client TCP payload cap on loopback.
package main

import (
	"errors"
	"flag"
	"io"
	"log"
	"math/rand/v2"
	"net"
	"sync/atomic"
	"time"
)

func main() {
	listen := flag.String("listen", "127.0.0.1:18445", "loopback listener")
	upstream := flag.String("upstream", "", "loopback upstream IP:port")
	profile := flag.String("profile", "typical", "hard (14500), typical (16384), or variable (15000–20000)")
	action := flag.String("action", "silent", "silent or reset")
	flag.Parse()

	budget := map[string]func() int64{
		"hard":     func() int64 { return 14500 },
		"typical":  func() int64 { return 16384 },
		"variable": func() int64 { return int64(15000 + rand.IntN(5001)) },
	}[*profile]
	if budget == nil || (*action != "silent" && *action != "reset") {
		log.Fatal("invalid profile or action")
	}
	listenAddr := loopback(*listen)
	upstreamAddr := loopback(*upstream)
	if upstreamAddr.Port == 0 {
		log.Fatal("upstream requires a nonzero port")
	}
	listener, err := net.ListenTCP("tcp", listenAddr)
	if err != nil {
		log.Fatal(err)
	}
	defer listener.Close()
	log.Printf("listening on %s for %s", listener.Addr(), upstreamAddr)
	for {
		client, err := listener.AcceptTCP()
		if err != nil {
			log.Fatal(err)
		}
		go forward(client, upstreamAddr, budget(), *action == "reset")
	}
}

func loopback(address string) *net.TCPAddr {
	target, err := net.ResolveTCPAddr("tcp", address)
	if err != nil || !target.IP.IsLoopback() {
		log.Fatalf("expected a loopback IP:port, got %q", address)
	}
	return target
}

func forward(client *net.TCPConn, target *net.TCPAddr, limit int64, reset bool) {
	defer client.Close()
	dialer := net.Dialer{Timeout: 5 * time.Second}
	server, err := dialer.Dial("tcp", target.String())
	if err != nil {
		log.Printf("upstream: %v", err)
		return
	}
	upstream := server.(*net.TCPConn)
	defer upstream.Close()
	var tripped atomic.Bool
	uplinkDone := make(chan struct{})
	go func() {
		defer close(uplinkDone)
		_, _ = io.Copy(upstream, client)
		_ = upstream.CloseWrite()
		// Once the peer has gone away, terminate a blocked discard.
		if tripped.Load() {
			_ = upstream.Close()
		}
	}()

	sent, err := io.CopyN(client, upstream, limit)
	var extra [1]byte
	if err == nil {
		_, err = io.ReadFull(upstream, extra[:])
		if err == nil {
			tripped.Store(true)
			log.Printf("cap src=%s dst=%s down=%d reset=%t", client.RemoteAddr(), client.LocalAddr(), sent, reset)
			if reset {
				_ = client.SetLinger(0)
				return
			}
			discardDone := make(chan struct{})
			go func() {
				defer close(discardDone)
				_, _ = io.Copy(io.Discard, upstream)
			}()
			<-uplinkDone
			_ = upstream.Close()
			<-discardDone
			return
		}
	}
	if !errors.Is(err, io.EOF) {
		log.Printf("forward %s, down=%d: %v", client.RemoteAddr(), sent, err)
	}
	_ = client.CloseWrite()
	<-uplinkDone
}
