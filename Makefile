VERSION ?= $(shell git describe --tags --always --dirty 2>/dev/null || echo dev)
LDFLAGS := -s -w -X main.version=$(VERSION)

.PHONY: build test vet install snapshot clean

build:
	go build -ldflags "$(LDFLAGS)" -o bin/loft ./cmd/loft

test:
	go test ./...

vet:
	go vet ./...
	@test -z "$$(gofmt -l .)" || (gofmt -l .; echo "gofmt needed"; exit 1)

install:
	go install -ldflags "$(LDFLAGS)" ./cmd/loft

# local dry run of the release (needs goreleaser)
snapshot:
	goreleaser release --snapshot --clean

clean:
	rm -rf bin dist
