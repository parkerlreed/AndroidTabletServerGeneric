# AndroidTabletServerGeneric

Turns an Android tablet into a USB/IP HID pen digitizer — no special PC-side driver or plugin needed. The tablet exposes a standard HID tablet device that the Linux kernel maps natively to evdev (`ABS_X`, `ABS_Y`, `ABS_PRESSURE`, `ABS_TILT_X/Y`, `BTN_TOOL_PEN`, etc.), making it work out of the box with libinput and any application that supports drawing tablets.

This is a companion to [AndroidTabletServer](https://github.com/dbalatoni13/AndroidTabletServer/) (which requires OpenTabletDriver). Use this app if you want zero PC-side setup.

---

## How it works

1. The app runs a USB/IP server on the tablet and presents a virtual HID digitizer with a descriptor built from the device's actual screen dimensions and DPI.
2. On the PC, `vhci-hcd` + `usbip attach` connects to it over ADB port-forwarding (`adb forward tcp:3240 tcp:3240`).
3. The kernel enumerates the device as a tablet input, libinput picks it up, and the cursor/pen follows the stylus.

Physical dimensions are derived at runtime from the screen's DPI so libinput reports correct resolution and pressure — no hardcoded values.

---

## PC setup

### Requirements

- `usbip` / `usbip-utils`
- `vhci-hcd` kernel module
- `adb`

### Auto-attach script

Create `/usr/local/bin/android-tablet-attach`:

```bash
#!/bin/bash
APP_PKG="org.cgutman.usbipserverforandroid.generic"

exec 9>/tmp/android-tablet-attach.lock
flock -n 9 || exit 0

export HOME=/home/<user>
export ADB_SERVER_SOCKET=tcp:localhost:5037

modprobe vhci-hcd

/usr/bin/adb start-server

sleep 3

if ! /usr/bin/adb shell pidof "$APP_PKG" &>/dev/null; then
    exit 0
fi

/usr/bin/adb forward tcp:3240 tcp:3240
/usr/bin/usbip attach -b 1-1 -r 127.0.0.1
```

```bash
sudo chmod +x /usr/local/bin/android-tablet-attach
```

### udev rule

Create `/etc/udev/rules.d/99-android-tablet.rules`:

```
ACTION=="add", SUBSYSTEM=="usb", ATTR{idVendor}=="18d1", \
  RUN+="/bin/systemd-run --no-block /usr/local/bin/android-tablet-attach"
```

Reload udev:

```bash
sudo udevadm control --reload
sudo udevadm trigger
```

---

## Usage

1. Launch **Tablet Server Generic** on the tablet.
2. On first launch the region selector appears — pick an aspect ratio that matches your monitor (or Full for 1:1 screen mapping).
3. Connect the tablet to the PC via USB. The auto-attach script runs automatically and the pen should be active within a few seconds.

### Region selector

Hold three fingers for ~400 ms anywhere on the screen to bring up the region selector. Tap a ratio to switch — the app restarts the USB/IP server so the PC re-enumerates with updated physical dimensions.

![Region selector](docs/region_selector_2.jpg)

The selected region's boundary is shown as a persistent blue outline on the tablet screen, indicating the active stylus sensing area.

---

## Compatibility

**Android tablet:** any device with a stylus and Android 8.0+ should work. Physical dimensions and DPI are read at runtime so no device-specific configuration is needed.

**PC:** developed and tested on Linux. USB/IP (`vhci-hcd`) and libinput are Linux-specific, so the auto-attach setup documented here is Linux-only. Other platforms are untested:

- **Windows** — [usbipd-win](https://github.com/dorssel/usbipd-win) implements USB/IP and the HID descriptor is standard, so it may work, but this has not been verified.
- **macOS** — no USB/IP client support in the base OS; untested.

---

## Building

Open in Android Studio and build normally. Requires API 26+.
