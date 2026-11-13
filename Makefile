# Everything builds and runs in containers; the host only needs Docker and adb.

# This machine's own settings (the TV's address, the server's) live in
# local.mk, which is not in git:   TV = 192.168.1.50:5555
-include local.mk
TV         ?=
SERVER_URL ?=
ADB        ?= /opt/android-sdk/platform-tools/adb
APK        := tv/app/build/outputs/apk/release/app-release.apk

# Every build gets a number that only grows (minutes since 1970), so a TV can
# tell that the build on the server is newer than its own.
BUILD_NUMBER := $(shell expr $$(date +%s) / 60)
BUILD_NAME   := $(shell date +%Y.%m.%d-%H%M)

GRADLE_FLAGS := -PbuildNumber=$(BUILD_NUMBER) -PbuildName=$(BUILD_NAME) $(if $(SERVER_URL),-PserverUrl=$(SERVER_URL))

.PHONY: up down logs tv-image tv install tv-setup publish desktop desktop-family desktop-tv desktop-test need-tv

up:            ## build and start the server
	SMOTOR_VERSION=$(BUILD_NAME) docker compose up -d --build

down:          ## stop the server
	docker compose down

logs:
	docker compose logs -f --tail 50

tv-image:      ## build the Android build environment (once)
	docker build -f tv/Dockerfile.build -t smotor-tv-build tv

tv:            ## build the TV app
	docker run --rm --network host -u $$(id -u):$$(id -g) -v "$(CURDIR)/tv":/src -v smotor-tv-cache:/cache \
		smotor-tv-build gradle --no-daemon -q assembleRelease $(GRADLE_FLAGS)

need-tv:
	@test -n "$(TV)" || { echo "Set the TV's adb address: echo 'TV = 192.168.1.50:5555' >> local.mk"; exit 1; }

install: need-tv tv    ## build the TV app and install it on the TV over adb
	$(ADB) connect $(TV)
	$(ADB) -s $(TV) install -r $(APK)

tv-setup: need-tv      ## once per TV, after the first install: let the app update itself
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

# The server as a double-click program for Windows and macOS, in dist/*.zip.
DESKTOP = docker run --rm --network host -v "$(CURDIR)":/src -v smotor-go-cache:/go \
	-e CGO_ENABLED=0 -e OWNER=$$(id -u):$$(id -g) golang:1.27-alpine sh /src/packaging/desktop.sh $(BUILD_NAME)

# The TV app that ships with the programs: built without this machine's server
# address, since it will look for a server on somebody else's network.
desktop-tv:
	$(MAKE) tv SERVER_URL= BUILD_NUMBER=$(BUILD_NUMBER) BUILD_NAME=$(BUILD_NAME)
	mkdir -p dist
	cp $(APK) dist/smotor-tv.apk
	printf '{"versionCode": %s, "versionName": "%s"}\n' $(BUILD_NUMBER) $(BUILD_NAME) > dist/version.json

desktop: desktop-tv         ## Windows and macOS programs with the TV app inside, fit to publish: no keys
	$(DESKTOP)

desktop-family: desktop-tv  ## the same with this machine's catalogue keys inside; never publish these
	$(DESKTOP) /src/.env

# Starts the Windows program from dist/ under Wine and plays a film through it.
# It needs port 8090, so the server is stopped for the duration. It is only
# stopped, never removed: its data is a folder, not a volume, but do not run
# "docker system prune" while a test is going.
desktop-test:    ## run the Windows build under Wine (after make desktop)
	docker build --network host -q -t smotor-wine-test packaging/wine-test
	-docker compose stop
	-docker run --rm --network host -v "$(CURDIR)/dist/windows/smotor":/win -v "$(CURDIR)/packaging/wine-test/run.sh":/run.sh:ro smotor-wine-test sh /run.sh
	docker compose start

# Pictures for the README, taken from the TV.
NAME    ?= shot
SECONDS ?= 20
SHOTS   := docs/screenshots

.PHONY: shot record
shot: need-tv      ## screenshot of the TV: make shot NAME=home
	$(ADB) connect $(TV)
	$(ADB) -s $(TV) exec-out screencap -p > $(SHOTS)/$(NAME).png

record: need-tv    ## screen recording of the TV, also as a GIF: make record NAME=demo SECONDS=20
	$(ADB) connect $(TV)
	$(ADB) -s $(TV) shell screenrecord --time-limit $(SECONDS) --size 1280x720 /sdcard/smotor-record.mp4
	$(ADB) -s $(TV) pull /sdcard/smotor-record.mp4 $(SHOTS)/$(NAME).mp4
	$(ADB) -s $(TV) shell rm /sdcard/smotor-record.mp4
	# ffmpeg from the server image, so that nothing is installed on this machine.
	docker run --rm -u $$(id -u):$$(id -g) -v "$(CURDIR)/$(SHOTS)":/w -w /w --entrypoint ffmpeg smotor-server \
		-y -loglevel error -i $(NAME).mp4 -vf "fps=10,scale=640:-1:flags=lanczos,split[a][b];[a]palettegen[p];[b][p]paletteuse" $(NAME).gif
