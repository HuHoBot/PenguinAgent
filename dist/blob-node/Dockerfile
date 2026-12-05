FROM golang:1.27-alpine AS build
WORKDIR /src
COPY go.mod .
COPY *.go ./
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/blob-node .

FROM scratch
COPY --from=build /out/blob-node /blob-node
USER 65532:65532
VOLUME ["/data"]
EXPOSE 8080
ENTRYPOINT ["/blob-node"]
CMD ["--listen", ":8080", "--root", "/data"]
