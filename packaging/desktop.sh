#!/bin/sh
# Builds the server as a program for Windows and macOS: one folder (or .app)
# that starts with a double click, no Docker. Runs inside the Go build
# container; see the Makefile, target "desktop".
#
#   packaging/desktop.sh <version> [env file to ship as smotor.env]
set -eu

VERSION="$1"
KEYS="${2:-}"
OUT=/src/dist
CACHE=$OUT/.cache
FLAGS="-s -w -X main.version=$VERSION"

apk add --no-cache zip unzip curl >/dev/null
rm -rf "$OUT/windows" "$OUT/mac-apple-silicon" "$OUT/mac-intel" "$OUT"/*.zip
mkdir -p "$CACHE"

# ffprobe reads the list of audio tracks. The server works without it (the
# player then picks the track by itself), so a failed download is not fatal.
fetch() { # fetch <url> <file>
	[ -s "$CACHE/$2" ] || curl -fsSL --retry 2 -o "$CACHE/$2" "$1" || { rm -f "$CACHE/$2"; echo "!! no ffprobe: could not download $1" >&2; return 1; }
}

readme() { # readme <file> <how to start> <how to stop> <first-run warning>
	cat > "$1" <<TXT
smotor $VERSION

КАК ЗАПУСТИТЬ
$2
Откроется страница smotor в браузере. Телевизор в той же сети Wi-Fi найдёт
программу сам: вверху страницы появится «Приложение smotor на ТВ: подключено».

ПРИЛОЖЕНИЕ ДЛЯ ТЕЛЕВИЗОРА
Файл smotor-tv.apk лежит рядом. Поставить его на телевизор можно с флешки
или открыв на телевизоре адрес со страницы smotor («Дополнительно»),
например в приложении Downloader. Дальше приложение обновляется само.

ПРИ ПЕРВОМ ЗАПУСКЕ
$4

ПОКА ИДЁТ ФИЛЬМ
Компьютер должен быть включён. Засыпать ему smotor не даст сам.

КАК ОСТАНОВИТЬ
$3

Только для материалов в общественном достоянии или тех, на просмотр которых
у вас есть лицензия. Только для некоммерческого использования.

Оригинальный плеер и приложение smotor разработаны sinopsys.
https://github.com/Sinopsys/smotor
TXT
}

cd /src/server

# ---- Windows ----
W=$OUT/windows/smotor
mkdir -p "$W"
# windowsgui: no black console window behind the tray icon.
GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "$FLAGS -H=windowsgui" -o "$W/smotor.exe" .
if fetch https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-lgpl.zip ffmpeg-win64.zip; then
	unzip -q -o -j "$CACHE/ffmpeg-win64.zip" '*/bin/ffprobe.exe' -d "$W"
fi
[ -z "$KEYS" ] || grep -E '^(TMDB_TOKEN|OMDB_KEY)=' "$KEYS" > "$W/smotor.env"
cp "$OUT/smotor-tv.apk" "$OUT/version.json" "$W/"
readme "$W/ПРОЧТИ.txt" \
	"Двойной щелчок по smotor.exe. Рядом с часами появится жёлтый кружок." \
	"Правый щелчок по жёлтому кружку рядом с часами → «Выйти»." \
	"Windows может показать синее окно «Система Windows защитила ваш компьютер»:
нажми «Подробнее» → «Выполнить в любом случае».
Затем брандмауэр спросит про доступ к сети: нажми «Разрешить доступ»,
иначе телевизор не увидит программу."
(cd "$OUT/windows" && zip -q -r "$OUT/smotor-windows.zip" smotor)

# ---- macOS ----
mac() { # mac <folder> <GOARCH> <ffprobe arch>
	A="$OUT/$1/smotor.app/Contents"
	mkdir -p "$A/MacOS"
	GOOS=darwin GOARCH="$2" go build -trimpath -ldflags "$FLAGS" -o "$A/MacOS/smotor" .
	if fetch "https://ffmpeg.martin-riedl.de/redirect/latest/macos/$3/release/ffprobe.zip" "ffprobe-mac-$3.zip"; then
		unzip -q -o -j "$CACHE/ffprobe-mac-$3.zip" ffprobe -d "$A/MacOS"
		chmod +x "$A/MacOS/ffprobe"
	fi
	[ -z "$KEYS" ] || grep -E '^(TMDB_TOKEN|OMDB_KEY)=' "$KEYS" > "$A/MacOS/smotor.env"
	# Inside the bundle, where the server looks for it; and beside it, to carry to a TV on a stick.
	cp "$OUT/smotor-tv.apk" "$OUT/version.json" "$A/MacOS/"
	cp "$OUT/smotor-tv.apk" "$OUT/$1/"
	cat > "$A/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
	<key>CFBundleName</key><string>smotor</string>
	<key>CFBundleIdentifier</key><string>dev.local.smotor.server</string>
	<key>CFBundleExecutable</key><string>smotor</string>
	<key>CFBundlePackageType</key><string>APPL</string>
	<key>CFBundleShortVersionString</key><string>$VERSION</string>
	<key>NSHumanReadableCopyright</key><string>© 2026 sinopsys. GNU AGPL v3.</string>
	<!-- No window and no Dock icon: the page in the browser is the interface. -->
	<key>LSUIElement</key><true/>
</dict></plist>
PLIST
	readme "$OUT/$1/ПРОЧТИ.txt" \
		"Двойной щелчок по smotor. Значка в Dock не будет: программа работает в фоне." \
		"На странице smotor: «Дополнительно» → «Выйти из smotor»." \
		"macOS скажет, что программа от неизвестного разработчика. Открой её так:
правый щелчок по smotor → «Открыть» → ещё раз «Открыть». Нужно один раз.
Если спросит про входящие сетевые подключения, нажми «Разрешить»."
	(cd "$OUT/$1" && zip -q -r -y "$OUT/smotor-$1.zip" .)
}
mac mac-apple-silicon arm64 arm64
mac mac-intel amd64 amd64

chown -R "$OWNER" "$OUT"
ls -lh "$OUT"/*.zip
