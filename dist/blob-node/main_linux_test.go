//go:build linux

package main

import (
	"crypto/sha256"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func testStore(t *testing.T) (*cas, string) {
	t.Helper()
	root := t.TempDir()
	store, err := openCAS(root, true)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = store.close() })
	return store, root
}

func writeBlob(t *testing.T, root string, content []byte) string {
	t.Helper()
	digest := fmt.Sprintf("%x", sha256.Sum256(content))
	if err := os.WriteFile(filepath.Join(root, "blobs", "sha256", digest), content, 0644); err != nil {
		t.Fatal(err)
	}
	return digest
}

func response(t *testing.T, handler http.Handler, method, target string) *httptest.ResponseRecorder {
	t.Helper()
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, httptest.NewRequest(method, target, nil))
	return rec
}

func TestBlobGetHeadAndHealth(t *testing.T) {
	store, root := testStore(t)
	content := []byte("signed manifest still must be checked by the client\n")
	digest := writeBlob(t, root, content)
	handler := newHandler(store)
	url := blobPrefix + digest

	got := response(t, handler, http.MethodGet, url)
	if got.Code != http.StatusOK || got.Body.String() != string(content) {
		t.Fatalf("GET: code=%d body=%q", got.Code, got.Body.String())
	}
	if got.Header().Get("Content-Length") != fmt.Sprint(len(content)) || got.Header().Get("Content-Type") != "application/octet-stream" {
		t.Fatalf("GET headers: %v", got.Header())
	}
	if got.Header().Get("ETag") != `"`+digest+`"` {
		t.Fatalf("ETag: %q", got.Header().Get("ETag"))
	}
	head := response(t, handler, http.MethodHead, url)
	if head.Code != http.StatusOK || head.Body.Len() != 0 || head.Header().Get("Content-Length") != fmt.Sprint(len(content)) {
		t.Fatalf("HEAD: code=%d body=%q headers=%v", head.Code, head.Body.String(), head.Header())
	}
	if head.Header().Get("ETag") != got.Header().Get("ETag") {
		t.Fatal("HEAD and GET have different ETags")
	}

	for _, method := range []string{http.MethodGet, http.MethodHead} {
		health := response(t, handler, method, "/healthz")
		if health.Code != http.StatusOK || health.Header().Get("Content-Length") != "3" {
			t.Fatalf("%s /healthz: %d %v", method, health.Code, health.Header())
		}
		if method == http.MethodGet && health.Body.String() != "ok\n" {
			t.Fatalf("GET /healthz: %q", health.Body.String())
		}
		if method == http.MethodHead && health.Body.Len() != 0 {
			t.Fatalf("HEAD /healthz returned body: %q", health.Body.String())
		}
	}
}

func TestRejectTraversalAndNonCanonicalDigests(t *testing.T) {
	store, root := testStore(t)
	digest := writeBlob(t, root, []byte("legitimate"))
	handler := newHandler(store)
	bad := []string{
		blobPrefix + "../" + digest,
		blobPrefix + digest + "/../../healthz",
		blobPrefix + strings.ToUpper(digest),
		blobPrefix + digest[:63],
		blobPrefix + digest + "/",
		"/v1/blobs/sha256//" + digest,
		"/v1/blobs/sha256/%2e%2e/" + digest,
		"/v1/blobs/sha256/%2f" + digest,
		"/v1/blobs/sha256/" + digest[:2] + "%30" + digest[3:],
		"/healthz/",
		"/v1/blobs/sha512/" + digest,
	}
	for _, path := range bad {
		for _, method := range []string{http.MethodGet, http.MethodHead} {
			got := response(t, handler, method, path)
			if got.Code != http.StatusNotFound {
				t.Errorf("%s %s: got %d, want 404", method, path, got.Code)
			}
			if method == http.MethodHead && got.Body.Len() != 0 {
				t.Errorf("HEAD %s returned body", path)
			}
		}
	}
}

func TestWrongHashMissingAndSymlink(t *testing.T) {
	store, root := testStore(t)
	digest := writeBlob(t, root, []byte("original"))
	handler := newHandler(store)
	blob := filepath.Join(root, "blobs", "sha256", digest)
	if err := os.WriteFile(blob, []byte("tampered"), 0644); err != nil {
		t.Fatal(err)
	}
	for _, method := range []string{http.MethodGet, http.MethodHead} {
		got := response(t, handler, method, blobPrefix+digest)
		if got.Code != http.StatusNotFound {
			t.Errorf("corrupt blob %s: got %d", method, got.Code)
		}
		if method == http.MethodHead && got.Body.Len() != 0 {
			t.Fatal("HEAD error returned a body")
		}
	}
	if err := os.Remove(blob); err != nil {
		t.Fatal(err)
	}
	outside := filepath.Join(t.TempDir(), "outside")
	if err := os.WriteFile(outside, []byte("original"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, blob); err != nil {
		t.Fatal(err)
	}
	if got := response(t, handler, http.MethodGet, blobPrefix+digest); got.Code != http.StatusNotFound {
		t.Fatalf("symlink blob: got %d", got.Code)
	}
	if got := response(t, handler, http.MethodGet, blobPrefix+strings.Repeat("a", 64)); got.Code != http.StatusNotFound {
		t.Fatalf("missing blob: got %d", got.Code)
	}
}

func TestNoHTTPWrites(t *testing.T) {
	store, root := testStore(t)
	digest := writeBlob(t, root, []byte("immutable"))
	handler := newHandler(store)
	for _, url := range []string{blobPrefix + digest, "/healthz"} {
		for _, method := range []string{http.MethodPost, http.MethodPut, http.MethodDelete, http.MethodPatch} {
			got := response(t, handler, method, url)
			if got.Code != http.StatusMethodNotAllowed || got.Header().Get("Allow") != "GET, HEAD" {
				t.Errorf("%s %s: code=%d allow=%q", method, url, got.Code, got.Header().Get("Allow"))
			}
		}
	}
}

func TestRejectSymlinkedDirectories(t *testing.T) {
	root := t.TempDir()
	outside := t.TempDir()
	if err := os.Symlink(outside, filepath.Join(root, "blobs")); err != nil {
		t.Fatal(err)
	}
	if _, err := openCAS(root, false); err == nil {
		t.Fatal("symlinked blobs directory accepted")
	}
	if _, err := openCAS(root, true); err == nil {
		t.Fatal("import accepted symlinked blobs directory")
	}
	shaRoot := t.TempDir()
	if err := os.Mkdir(filepath.Join(shaRoot, "blobs"), 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(shaRoot, "blobs", "sha256")); err != nil {
		t.Fatal(err)
	}
	if _, err := openCAS(shaRoot, false); err == nil {
		t.Fatal("symlinked sha256 directory accepted")
	}
	if _, err := openCAS(shaRoot, true); err == nil {
		t.Fatal("import accepted symlinked sha256 directory")
	}
	linkedRoot := filepath.Join(t.TempDir(), "root")
	if err := os.Symlink(root, linkedRoot); err != nil {
		t.Fatal(err)
	}
	if _, err := openCAS(linkedRoot, false); err == nil {
		t.Fatal("symlinked root accepted")
	}
}

func TestAtomicImportIsIdempotentAndNeverOverwrites(t *testing.T) {
	root := t.TempDir()
	source := filepath.Join(t.TempDir(), "artifact.bin")
	body := []byte("offline CAS import test\n")
	if err := os.WriteFile(source, body, 0644); err != nil {
		t.Fatal(err)
	}
	expected := fmt.Sprintf("%x", sha256.Sum256(body))
	for i := 0; i < 2; i++ {
		got, err := importBlob(root, source)
		if err != nil || got != expected {
			t.Fatalf("import %d: digest=%q err=%v", i, got, err)
		}
	}
	path := filepath.Join(root, "blobs", "sha256", expected)
	contents, err := os.ReadFile(path)
	if err != nil || string(contents) != string(body) {
		t.Fatalf("published blob: %q %v", contents, err)
	}
	if err := os.WriteFile(path, []byte("corrupt"), 0644); err != nil {
		t.Fatal(err)
	}
	if _, err := importBlob(root, source); err == nil {
		t.Fatal("corrupt digest was overwritten or accepted")
	}
	contents, err = os.ReadFile(path)
	if err != nil || string(contents) != "corrupt" {
		t.Fatalf("existing digest overwritten: %q %v", contents, err)
	}
	entries, err := os.ReadDir(filepath.Dir(path))
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if strings.HasPrefix(entry.Name(), ".tmp-") {
			t.Fatalf("temporary import left behind: %s", entry.Name())
		}
	}
}

func TestHeadOverNetwork(t *testing.T) {
	store, root := testStore(t)
	content := []byte("network HEAD")
	digest := writeBlob(t, root, content)
	server := httptest.NewServer(newHandler(store))
	defer server.Close()
	request, err := http.NewRequest(http.MethodHead, server.URL+blobPrefix+digest, nil)
	if err != nil {
		t.Fatal(err)
	}
	resp, err := server.Client().Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	read, err := io.ReadAll(resp.Body)
	if err != nil || len(read) != 0 || resp.ContentLength != int64(len(content)) {
		t.Fatalf("HEAD wire response: status=%d length=%d body=%q err=%v", resp.StatusCode, resp.ContentLength, read, err)
	}
}
