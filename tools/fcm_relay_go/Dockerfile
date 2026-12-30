FROM --platform=$BUILDPLATFORM golang:1.27-alpine AS build
WORKDIR /src
COPY go.mod go.sum checker.js *.go ./
COPY vendor/ ./vendor/
ARG TARGETOS
ARG TARGETARCH
ENV GOTOOLCHAIN=local GOPROXY=off CGO_ENABLED=0
RUN GOOS=$TARGETOS GOARCH=$TARGETARCH go build -mod=vendor -trimpath -buildvcs=false -ldflags="-s -w" -o /relay . \
    && mkdir -m 0700 /data /ipc

FROM scratch
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/
COPY --from=build --chown=65532:65532 /data /data
COPY --from=build --chown=65532:65532 /ipc /ipc
COPY --from=build /relay /relay
ENV RELAY_DATA=/data
USER 65532:65532
EXPOSE 8787
ENTRYPOINT ["/relay"]
CMD ["daemon"]
