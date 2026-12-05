//go:build linux

package main

import (
	"crypto/rand"
	"crypto/sha256"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
)

func runImport(args []string) error {
	flags := flag.NewFlagSet("blob-node import", flag.ContinueOnError)
	root := flags.String("root", "", "writable CAS root (required; directory must exist)")
	if err := flags.Parse(args); err != nil {
		return err
	}
	if flags.NArg() != 1 {
		return errors.New("usage: blob-node import --root /data /path/to/local-file")
	}
	digest, err := importBlob(*root, flags.Arg(0))
	if err != nil {
		return err
	}
	fmt.Println(digest)
	return nil
}

// importBlob is an offline operator command, not an HTTP upload endpoint. A
// private temporary file is fsynced and then hard-linked under its digest;
// Link fails without replacing any pre-existing digest, including a symlink.
func importBlob(root, source string) (string, error) {
	if root == "" {
		return "", errors.New("--root is required")
	}
	src, err := os.Open(source)
	if err != nil {
		return "", err
	}
	defer src.Close()
	before, err := src.Stat()
	if err != nil {
		return "", err
	}
	if !before.Mode().IsRegular() {
		return "", errors.New("source must be a regular file")
	}

	store, err := openCAS(root, true)
	if err != nil {
		return "", err
	}
	defer store.close()
	// Root.Link confines both link names to the opened directory. Confirm that
	// this second descriptor refers to the same no-follow CAS directory.
	shaRoot, err := os.OpenRoot(filepath.Join(root, "blobs", "sha256"))
	if err != nil {
		return "", err
	}
	defer shaRoot.Close()
	first, err := store.dir.Stat()
	if err != nil {
		return "", err
	}
	second, err := shaRoot.Stat(".")
	if err != nil {
		return "", err
	}
	if !os.SameFile(first, second) {
		return "", errors.New("CAS directory changed while opening it")
	}

	var name string
	var temp *os.File
	for attempt := 0; attempt < 5; attempt++ {
		var nonce [16]byte
		if _, err := rand.Read(nonce[:]); err != nil {
			return "", err
		}
		name = fmt.Sprintf(".tmp-%x", nonce)
		temp, err = shaRoot.OpenFile(name, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0644)
		if !errors.Is(err, os.ErrExist) {
			break
		}
	}
	if err != nil {
		return "", fmt.Errorf("create temporary blob: %w", err)
	}
	defer shaRoot.Remove(name)

	h := sha256.New()
	size, copyErr := io.Copy(io.MultiWriter(temp, h), src)
	if copyErr == nil {
		copyErr = temp.Sync()
	}
	closeErr := temp.Close()
	if copyErr != nil {
		return "", fmt.Errorf("copy source: %w", copyErr)
	}
	if closeErr != nil {
		return "", fmt.Errorf("close temporary blob: %w", closeErr)
	}
	after, err := src.Stat()
	if err != nil {
		return "", err
	}
	if size != before.Size() || size != after.Size() || !before.ModTime().Equal(after.ModTime()) {
		return "", errors.New("source changed during import")
	}
	digest := fmt.Sprintf("%x", h.Sum(nil))
	if err := shaRoot.Link(name, digest); err != nil {
		if !errors.Is(err, os.ErrExist) {
			return "", fmt.Errorf("publish blob: %w", err)
		}
		// A duplicate import succeeds only if the existing regular file is
		// authentic; never replace a corrupt digest or a symlink.
		file, err := store.openBlob(digest)
		if err != nil {
			return "", fmt.Errorf("existing digest is not a regular blob: %w", err)
		}
		defer file.Close()
		if _, err := checkBlob(file, digest); err != nil {
			return "", fmt.Errorf("existing digest is invalid: %w", err)
		}
		return digest, nil
	}
	// Persist the newly published directory entry as well as file contents.
	dir, err := shaRoot.Open(".")
	if err != nil {
		return "", err
	}
	syncErr := dir.Sync()
	closeErr = dir.Close()
	if syncErr != nil {
		return "", fmt.Errorf("sync CAS directory: %w", syncErr)
	}
	if closeErr != nil {
		return "", closeErr
	}
	return digest, nil
}
