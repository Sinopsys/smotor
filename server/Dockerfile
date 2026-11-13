FROM golang:1.27-alpine AS build
WORKDIR /src
# Dependencies are a separate layer so that editing code does not re-download them.
COPY go.mod go.sum ./
RUN go mod download
COPY . .
ARG VERSION=dev
RUN CGO_ENABLED=0 go build -trimpath -ldflags "-X main.version=${VERSION}" -o /smotor .

FROM alpine:3.22
# ffprobe reads track lists; ffmpeg will transcode.
RUN apk add --no-cache ca-certificates ffmpeg
COPY --from=build /smotor /usr/local/bin/smotor
VOLUME /data
EXPOSE 8090 42069/tcp 42069/udp
ENTRYPOINT ["smotor"]
