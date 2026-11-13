package main

import (
	"bytes"
	"encoding/binary"
	"os"
	"runtime"
	"time"

	"fyne.io/systray"
)

func init() {
	// The tray's message loop has to stay on the thread the program started on.
	runtime.LockOSThread()
}

// runWithTray runs the server behind an icon in the notification area: the
// only sign, for somebody who started it with a double click, that it is on.
func runWithTray(serve func(), actions trayActions) {
	go serve()
	systray.Run(func() {
		systray.SetIcon(trayIcon())
		systray.SetTitle("smotor")
		systray.SetTooltip("smotor работает")
		open := systray.AddMenuItem("Открыть smotor", "")
		awake := systray.AddMenuItemCheckbox("Не давать компьютеру спать, пока идёт фильм", "", actions.awake())
		systray.AddSeparator()
		quit := systray.AddMenuItem("Выйти", "")
		go func() {
			// The same setting can be changed on the page; keep the tick honest.
			sync := time.NewTicker(3 * time.Second)
			for {
				select {
				case <-open.ClickedCh:
					actions.open()
				case <-awake.ClickedCh:
					actions.setAwake(!awake.Checked())
				case <-sync.C:
				case <-quit.ClickedCh:
					systray.Quit()
					return
				}
				if actions.awake() {
					awake.Check()
				} else {
					awake.Uncheck()
				}
			}
		}()
	}, func() {
		actions.beforeQuit()
		os.Exit(0)
	})
}

// trayIcon draws the smotor dot as a 32x32 .ico, so no image file has to ship.
func trayIcon() []byte {
	const size = 32
	pixels := make([]byte, 0, size*size*4)
	for y := size - 1; y >= 0; y-- { // bitmap rows go bottom-up
		for x := 0; x < size; x++ {
			dx, dy := float64(x)-15.5, float64(y)-15.5
			if dx*dx+dy*dy <= 12*12 {
				pixels = append(pixels, 0x3d, 0xb8, 0xf5, 0xff) // BGRA of #f5b83d
			} else {
				pixels = append(pixels, 0, 0, 0, 0)
			}
		}
	}
	mask := make([]byte, size*size/8) // all zero: the alpha channel decides

	var ico bytes.Buffer
	write := func(values ...any) {
		for _, v := range values {
			binary.Write(&ico, binary.LittleEndian, v)
		}
	}
	imageBytes := uint32(40 + len(pixels) + len(mask))
	write(uint16(0), uint16(1), uint16(1))                                      // file header: one icon
	write(uint8(size), uint8(size), uint8(0), uint8(0), uint16(1), uint16(32)) // directory entry
	write(imageBytes, uint32(22))
	write(uint32(40), int32(size), int32(size*2), uint16(1), uint16(32)) // bitmap header; height counts the mask too
	write(uint32(0), uint32(len(pixels)+len(mask)), int32(0), int32(0), uint32(0), uint32(0))
	ico.Write(pixels)
	ico.Write(mask)
	return ico.Bytes()
}
