// Command site serves deterministic workloads on a loopback listener.
package main

import (
	"bytes"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"strconv"
	"time"
)

func payload(size int) []byte {
	data := make([]byte, size)
	for i := range data {
		data[i] = byte(i)
	}
	return data
}

func main() {
	addr := flag.String("listen", "127.0.0.1:18080", "loopback address")
	flag.Parse()
	host, _, err := net.SplitHostPort(*addr)
	if ip := net.ParseIP(host); err != nil || ip == nil || !ip.IsLoopback() {
		log.Fatal("listen address must be a loopback IP and port")
	}
	files := map[string][]byte{"/2m.bin": payload(2 << 20), "/10m.bin": payload(10 << 20)}
	files["/asset/00.css"] = append([]byte("body { font-family: sans-serif; }"), bytes.Repeat([]byte("/* fixture */\n"), 160)...)
	files["/asset/01.js"] = append([]byte("document.documentElement.dataset.fixture = 'ready';\n"),
		bytes.Repeat([]byte("// fixture\n"), 900)...)
	for i := 2; i < 18; i++ {
		files[fmt.Sprintf("/asset/%02d.svg", i)] = []byte(
			`<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32"><rect width="32" height="32"/><!--` +
				string(bytes.Repeat([]byte("bench "), ((2<<10)+i*8800)/6)) + `--></svg>`)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if data, ok := files[r.URL.Path]; ok {
			if r.URL.Path == "/2m.bin" || r.URL.Path == "/10m.bin" {
				w.Header().Set("Content-Type", "application/octet-stream")
				w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, r.URL.Path[1:]))
			} else if r.URL.Path == "/asset/00.css" {
				w.Header().Set("Content-Type", "text/css")
			} else if r.URL.Path == "/asset/01.js" {
				w.Header().Set("Content-Type", "text/javascript")
			} else {
				w.Header().Set("Content-Type", "image/svg+xml")
			}
			w.Header().Set("Content-Length", strconv.Itoa(len(data)))
			_, _ = w.Write(data)
			return
		}
		if r.URL.Path != "/" && r.URL.Path != "/page2" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		fmt.Fprint(w, `<!doctype html><meta charset="utf-8"><title>Local traffic fixture</title><h1>Local traffic fixture</h1><a href="/page2">Next page</a>`)
		fmt.Fprint(w, `<link rel="stylesheet" href="/asset/00.css"><script defer src="/asset/01.js"></script>`)
		for i := 2; i < 18; i++ {
			fmt.Fprintf(w, `<img src="/asset/%02d.svg" alt="Fixture %d">`, i, i)
		}
	})
	mux.HandleFunc("POST /api/echo", func(w http.ResponseWriter, r *http.Request) {
		data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 1500))
		if err != nil {
			http.Error(w, "Invalid body", http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "application/octet-stream")
		_, _ = w.Write(data)
	})
	mux.HandleFunc("POST /upload", func(w http.ResponseWriter, r *http.Request) {
		data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 2<<20))
		if err != nil || !bytes.Equal(data, files["/2m.bin"]) {
			http.Error(w, "Invalid body", http.StatusBadRequest)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	})
	log.Fatal((&http.Server{Addr: *addr, Handler: mux, ReadHeaderTimeout: 5 * time.Second}).ListenAndServe())
}
