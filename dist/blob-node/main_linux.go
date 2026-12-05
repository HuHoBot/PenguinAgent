//go:build linux

package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const blobPrefix = "/v1/blobs/sha256/"

func main() {
	var err error
	if len(os.Args) > 1 && os.Args[1] == "import" {
		err = runImport(os.Args[2:])
	} else {
		err = runServe(os.Args[1:])
	}
	if err != nil {
		log.Fatal(err)
	}
}

func runServe(args []string) error {
	flags := flag.NewFlagSet("blob-node", flag.ContinueOnError)
	listen := flags.String("listen", ":8080", "TCP listen address")
	root := flags.String("root", "", "read-only CAS root (required)")
	if err := flags.Parse(args); err != nil {
		return err
	}
	if flags.NArg() != 0 {
		return errors.New("usage: blob-node --listen :8080 --root /data")
	}
	store, err := openCAS(*root, false)
	if err != nil {
		return err
	}
	defer store.close()

	listener, err := net.Listen("tcp", *listen)
	if err != nil {
		return err
	}
	defer listener.Close()

	server := &http.Server{
		Handler:           newHandler(store),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      30 * time.Minute, // finite, but allows large downloads
		IdleTimeout:       30 * time.Second,
		MaxHeaderBytes:    8 << 10,
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	shutdownDone := make(chan struct{})
	go func() {
		defer close(shutdownDone)
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		defer cancel()
		if err := server.Shutdown(shutdown); err != nil {
			log.Printf("shutdown: %v", err)
			_ = server.Close()
		}
	}()
	log.Printf("serving immutable blobs on %s", listener.Addr())
	serveErr := server.Serve(listener)
	stop()
	<-shutdownDone // keep the CAS descriptor open for in-flight requests
	if serveErr != nil && !errors.Is(serveErr, http.ErrServerClosed) {
		return serveErr
	}
	return nil
}

func validDigest(digest string) bool {
	if len(digest) != 64 {
		return false
	}
	for i := 0; i < len(digest); i++ {
		if (digest[i] < '0' || digest[i] > '9') && (digest[i] < 'a' || digest[i] > 'f') {
			return false
		}
	}
	return true
}

func newHandler(store *cas) http.Handler {
	// Bound simultaneous disk hashing and open descriptors under heavy traffic.
	slots := make(chan struct{}, 32)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		path := r.URL.Path
		if r.URL.EscapedPath() != path { // reject encoded separators and aliases
			requestError(w, r, http.StatusNotFound)
			return
		}
		if path == "/healthz" {
			if !readMethod(w, r) {
				return
			}
			w.Header().Set("Cache-Control", "no-store")
			w.Header().Set("Content-Type", "text/plain; charset=utf-8")
			w.Header().Set("Content-Length", "3")
			w.WriteHeader(http.StatusOK)
			if r.Method == http.MethodGet {
				_, _ = io.WriteString(w, "ok\n")
			}
			return
		}

		if !strings.HasPrefix(path, blobPrefix) || !validDigest(strings.TrimPrefix(path, blobPrefix)) {
			requestError(w, r, http.StatusNotFound)
			return
		}
		if !readMethod(w, r) {
			return
		}
		select {
		case slots <- struct{}{}:
			defer func() { <-slots }()
		default:
			requestError(w, r, http.StatusServiceUnavailable)
			return
		}

		digest := strings.TrimPrefix(path, blobPrefix)
		file, err := store.openBlob(digest)
		if err != nil {
			// Do not disclose whether a symlink, special file, or absent file exists.
			requestError(w, r, http.StatusNotFound)
			return
		}
		defer file.Close()
		size, err := checkBlob(file, digest)
		if err != nil {
			if errors.Is(err, errWrongHash) || errors.Is(err, errNotBlob) {
				requestError(w, r, http.StatusNotFound)
			} else {
				log.Printf("read %s: %v", digest, err)
				requestError(w, r, http.StatusInternalServerError)
			}
			return
		}
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
		w.Header().Set("ETag", fmt.Sprintf("\"%s\"", digest))
		w.Header().Set("Content-Length", strconv.FormatInt(size, 10))
		w.WriteHeader(http.StatusOK)
		if r.Method == http.MethodHead {
			return
		}
		if _, err := io.CopyN(w, file, size); err != nil {
			log.Printf("send %s: %v", digest, err)
		}
	})
}

func readMethod(w http.ResponseWriter, r *http.Request) bool {
	if r.Method == http.MethodGet || r.Method == http.MethodHead {
		return true
	}
	w.Header().Set("Allow", "GET, HEAD")
	requestError(w, r, http.StatusMethodNotAllowed)
	return false
}

func requestError(w http.ResponseWriter, r *http.Request, code int) {
	if r.Method == http.MethodHead {
		w.WriteHeader(code)
		return
	}
	http.Error(w, http.StatusText(code), code)
}
