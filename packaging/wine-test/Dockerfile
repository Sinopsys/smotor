FROM debian:trixie-slim
RUN apt-get update && apt-get install -y --no-install-recommends wine wine64 xvfb xauth curl ca-certificates procps && rm -rf /var/lib/apt/lists/*
ENV WINEDEBUG=-all WINEPREFIX=/wineprefix
RUN xvfb-run -a wineboot --init >/dev/null 2>&1; wineserver -w || true
