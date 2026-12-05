# PenguinAgent blob-node

A **voluntary, read-only artifact mirror**. This independent Linux Go binary serves content-addressed files. It has no HTTP upload or administrative API, does not sign manifests, and **is not a trust authority**: clients must verify the pinned Ed25519 manifest signature and every downloaded SHA-256 digest themselves.

## Local setup

Requires Linux and Go 1.27+ (standard library only). Run from this directory:

```sh
mkdir -p data/blobs/sha256
go run . import --root ./data /path/to/artifact.bin   # prints lowercase SHA-256
# Import must run as an operator with write permission, before read-only serving.
go run . --listen 127.0.0.1:8080 --root ./data
```

Import hashes a regular local file, fsyncs it, and atomically hard-links it into `root/blobs/sha256/<digest>` without replacing an existing file. A second import of the same bytes is safe; a pre-existing corrupt blob or symlink is an error. Do not modify published blobs. `--root` must already exist; serving requires `blobs/sha256` to exist and never writes to it. The root, `blobs`, and `sha256` directory entries and blob files may not be symlinks. The source path is a trusted operator choice; import is **not** available through HTTP. After a crash during import, an unserved `.tmp-*` file may remain in the CAS directory and can be removed by the operator.

```sh
# Replace DIGEST with the lowercase 64-character digest printed by import.
curl -I "http://127.0.0.1:8080/v1/blobs/sha256/${DIGEST}"
curl http://127.0.0.1:8080/healthz
```

Only `GET` and `HEAD /v1/blobs/sha256/<exact-lowercase-64-hex-digest>` and `GET` and `HEAD /healthz` are supported. Blobs have `Content-Type: application/octet-stream`, exact `Content-Length`, digest `ETag`, immutable cache headers, and no body on HEAD. A missing, malformed, symlinked, or corrupt blob returns 404; writes on valid routes return 405. Each request rehashes the file before sending it; this is deliberately conservative and may be costly for very large artifacts. No ranges or upload endpoint are offered. A concurrent external modification between hashing and sending still requires the client's independent hash check.

## Docker Compose

```sh
mkdir -p data/blobs/sha256
# Populate data with the local import command above, or an equivalent trusted CAS tool.
docker compose up --build -d
```

[`Dockerfile`](Dockerfile) builds a static (`CGO_ENABLED=0`) Go Linux binary in a multi-stage image; the scratch runtime runs as UID/GID 65532. [`compose.yaml`](compose.yaml) mounts `./data` read-only at `/data`, uses a read-only container filesystem, drops capabilities, and publishes port 8080. Ensure the host directory and files are readable by UID 65532. The image declares `/data` as its volume; when running without Compose, **also** mount it read-only and set Docker `--read-only` (for example `-v /absolute/cas:/data:ro --read-only`). Serve over HTTPS using a reverse proxy or other authenticated transport as appropriate; the bare node listens over HTTP and must never be used to bypass client signature/hash verification.

## Contributor enrollment

Running a node does not enroll it automatically. A volunteer operator supplies its reachable HTTPS base URL, contact, and availability to the PenguinAgent administrator. The administrator reviews and approves the volunteer before adding the node to the Worker-managed approved-node listing (implemented separately, not by blob-node). Until approval, clients must not treat it as a Worker-approved source. Approval and transport reachability do **not** replace the client's pinned Ed25519 manifest verification or artifact hash checks; mirrors are untrusted byte sources.

## Test

```sh
go test ./...
go test -race ./...
CGO_ENABLED=0 go build -o blob-node .
```

The tests cover traversal and noncanonical paths, corrupt/missing digests, symlinks, HTTP method restrictions, health, GET/HEAD lengths and bodies, and atomic import behavior. The service is Linux-only because it uses descriptor-relative `openat` with `O_NOFOLLOW` to prevent symlink/path races.
