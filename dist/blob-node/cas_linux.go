//go:build linux

package main

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"syscall"
)

var errNotBlob = errors.New("not a regular blob")
var errWrongHash = errors.New("blob contents do not match digest")

// cas holds an open descriptor for root/blobs/sha256. Every lookup is relative
// to that descriptor, so renaming a directory or inserting a symlink cannot
// change which directory a request reads from.
type cas struct {
	dir *os.File
}

func openCAS(root string, create bool) (*cas, error) {
	if root == "" {
		return nil, errors.New("--root is required")
	}
	root, err := filepath.Abs(root)
	if err != nil {
		return nil, err
	}
	rootFD, err := syscall.Open(root, syscall.O_RDONLY|syscall.O_DIRECTORY|syscall.O_NOFOLLOW|syscall.O_CLOEXEC, 0)
	if err != nil {
		return nil, fmt.Errorf("open root: %w", err)
	}
	defer syscall.Close(rootFD)

	if create {
		if err := mkdirAt(rootFD, "blobs"); err != nil {
			return nil, err
		}
	}
	blobsFD, err := syscall.Openat(rootFD, "blobs", syscall.O_RDONLY|syscall.O_DIRECTORY|syscall.O_NOFOLLOW|syscall.O_CLOEXEC, 0)
	if err != nil {
		return nil, fmt.Errorf("open blobs directory (symlinks are forbidden): %w", err)
	}
	defer syscall.Close(blobsFD)

	if create {
		if err := mkdirAt(blobsFD, "sha256"); err != nil {
			return nil, err
		}
	}
	shaFD, err := syscall.Openat(blobsFD, "sha256", syscall.O_RDONLY|syscall.O_DIRECTORY|syscall.O_NOFOLLOW|syscall.O_CLOEXEC, 0)
	if err != nil {
		return nil, fmt.Errorf("open sha256 directory (symlinks are forbidden): %w", err)
	}
	return &cas{dir: os.NewFile(uintptr(shaFD), "blobs/sha256")}, nil
}

func mkdirAt(parent int, name string) error {
	if err := syscall.Mkdirat(parent, name, 0755); err != nil && !errors.Is(err, syscall.EEXIST) {
		return fmt.Errorf("create %s directory: %w", name, err)
	}
	return nil
}

func (c *cas) close() error { return c.dir.Close() }

func (c *cas) openBlob(digest string) (*os.File, error) {
	if !validDigest(digest) {
		return nil, errNotBlob
	}
	// O_NOFOLLOW rejects even in-root symlinks. O_NONBLOCK prevents a malicious
	// FIFO from tying up a request before its file type can be checked.
	fd, err := syscall.Openat(int(c.dir.Fd()), digest, syscall.O_RDONLY|syscall.O_NOFOLLOW|syscall.O_NONBLOCK|syscall.O_CLOEXEC, 0)
	if err != nil {
		return nil, err
	}
	file := os.NewFile(uintptr(fd), digest)
	info, err := file.Stat()
	if err != nil {
		file.Close()
		return nil, err
	}
	if !info.Mode().IsRegular() {
		file.Close()
		return nil, errNotBlob
	}
	return file, nil
}

// checkBlob validates the entire artifact before sending any bytes, including
// for HEAD. Clients MUST independently verify the signed manifest and digest.
func checkBlob(file *os.File, digest string) (int64, error) {
	info, err := file.Stat()
	if err != nil {
		return 0, err
	}
	if !info.Mode().IsRegular() {
		return 0, errNotBlob
	}
	hash := sha256.New()
	size, err := io.Copy(hash, file)
	if err != nil {
		return 0, err
	}
	if size != info.Size() || fmt.Sprintf("%x", hash.Sum(nil)) != digest {
		return 0, errWrongHash
	}
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		return 0, err
	}
	return size, nil
}
