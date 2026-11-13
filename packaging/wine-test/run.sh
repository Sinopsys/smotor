#!/bin/sh
# Runs the Windows build under Wine and uses it the way a TV would: adds a
# public-domain film from the Internet Archive, plays its start and its end,
# reads its tracks with ffprobe.exe, and prints the program's own log.
#
# Wine is not Windows: it proves that the program starts, serves, streams and
# logs, but not how NTFS or the Windows firewall behave. See the Makefile,
# target "desktop-test". Port 8090 must be free: stop the server first.
B=http://127.0.0.1:8090
D="/wineprefix/drive_c/users/root/AppData/Roaming/smotor"
cd /win
# Wine cannot open UDP sockets the way Go asks for them; TCP is enough here.
SMOTOR_TCP_ONLY=1 xvfb-run -a wine smotor.exe >/tmp/wine.out 2>&1 &
for i in $(seq 1 40); do curl -s -m 2 $B/api/status >/dev/null && break; sleep 1; done
echo "== status"; curl -s -m 5 $B/api/status; echo

echo "== add a film"
curl -s -m 60 -X POST -H 'Content-Type: application/json' -d '{}' "$B/api/discover/${ITEM:-sex_madness}"; echo
for i in $(seq 1 60); do curl -s $B/api/torrents | grep -q '"ready":true' && break; sleep 2; done
T=$(curl -s $B/api/torrents | grep -o '"id":"[^"]*"' | head -1 | cut -d'"' -f4)
F=$(curl -s $B/api/titles | grep -o '"file":[0-9]*' | head -1 | cut -d: -f2)
echo "torrent $T, file $F"

fetch() { curl -s -m 120 -o /dev/null -w "%{http_code} %{size_download} bytes %{time_total}s\n" "$@"; }
echo "== stream: start";       fetch -r 0-3000000 $B/stream/$T/$F
echo "== stream: end";         fetch -r -2000000 $B/stream/$T/$F
echo "== tracks (ffprobe.exe)"; curl -s -m 150 $B/api/torrents/$T/files/$F/media | head -c 600; echo
echo "== stream: after probe"; fetch -r 5000000-9000000 $B/stream/$T/$F
echo "== log";                 curl -s -m 5 $B/api/log | grep -v "webrtc\|torrent.go\|^  msg=" | tail -20
