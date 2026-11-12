# Everything builds and runs in containers; the host only needs Docker and adb.
TV       ?= 192.168.1.155:5555
ADB      ?= /opt/android-sdk/platform-tools/adb
APK      := tv/app/build/outputs/apk/debug/app-debug.apk

.PHONY: up down logs tv-image tv install

up:            ## build and start the server
	docker compose up -d --build

down:          ## stop the server
	docker compose down

logs:
	docker compose logs -f --tail 50

tv-image:      ## build the Android build environment (once)
	docker build -f tv/Dockerfile.build -t smotor-tv-build tv

tv:            ## build the TV app
	docker run --rm --network host -u $$(id -u):$$(id -g) -v "$(CURDIR)/tv":/src -v smotor-tv-cache:/cache \
		smotor-tv-build gradle --no-daemon -q assembleDebug

install: tv    ## build the TV app and install it on the TV
	$(ADB) connect $(TV)
	$(ADB) -s $(TV) install -r $(APK)
