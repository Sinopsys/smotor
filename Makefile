# Everything builds and runs in containers; the host only needs Docker and adb.
TV       ?= 192.168.1.155:5555
ADB      ?= /opt/android-sdk/platform-tools/adb
APK      := tv/app/build/outputs/apk/debug/app-debug.apk

# Every build gets a number that only grows (minutes since 1970), so a TV can
# tell that the build on the server is newer than its own.
BUILD_NUMBER := $(shell expr $$(date +%s) / 60)
BUILD_NAME   := $(shell date +%Y.%m.%d-%H%M)

.PHONY: up down logs tv-image tv install tv-setup publish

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
		smotor-tv-build gradle --no-daemon -q assembleDebug -PbuildNumber=$(BUILD_NUMBER) -PbuildName=$(BUILD_NAME)

install: tv    ## build the TV app and install it on the TV over adb
	$(ADB) connect $(TV)
	$(ADB) -s $(TV) install -r $(APK)

tv-setup:      ## once per TV, after the first install: let the app update itself
	$(ADB) connect $(TV)
	$(ADB) -s $(TV) shell appops set dev.local.smotor REQUEST_INSTALL_PACKAGES allow
	# TCL's app-boot manager drops broadcasts to apps without this, including the
	# one that tells the app how an update went.
	$(ADB) -s $(TV) shell appops set dev.local.smotor AUTO_START allow
	# App-ops reach the disk lazily; without this a power cut loses them.
	$(ADB) -s $(TV) shell appops write-settings

publish: tv    ## build the TV app and put it on the server; TVs then offer to update themselves
	printf '{"versionCode": %s, "versionName": "%s"}\n' $(BUILD_NUMBER) $(BUILD_NAME) > tv/app/build/version.json
	docker compose cp $(APK) server:/data/app/smotor-tv.apk
	docker compose cp tv/app/build/version.json server:/data/app/version.json
