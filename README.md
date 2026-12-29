# LineageOS for the Hisense A10 / A10 Ultra (HNR667N)

Unofficial LineageOS 23.2 (Android 16) for the Hisense A10 e-ink phone (Qualcomm QCM6690), built on top of the
phone's stock vendor and kernel (build 105).

> **Unofficial, experimental, use at your own risk.** You need an unlocked bootloader. Read
> [INSTALL.md](INSTALL.md) completely, including the no-gos, before flashing anything.

## Status

Grouped like the [LineageOS device support requirements](https://github.com/LineageOS/charter/blob/main/device-support-requirements.md)
(the checklist official LineageOS devices must pass). ✅ works · 🧪 needs more testing · ❌ doesn't work ·
— not on this phone.

### Hardware

| Requirement | Status |
|---|---|
| Audio: media playback, earpiece and loudspeaker | ✅ Works (loudspeaker call volume: see deviations) |
| Bluetooth audio (headphones) | ✅ Works |
| Bluetooth headset in calls | ✅ Works |
| USB-C headphones | ✅ Works |
| Audio extras: echo cancellation, second microphone | ✅ Works (no echo in loudspeaker calls) |
| FM radio | — |
| Phone calls (VoLTE) and mobile data 5G/LTE | ✅ Works (tested on one European carrier) |
| Wi-Fi calling (VoWiFi) | ✅ Works (tested on one European carrier) |
| SMS / MMS | ✅ SMS works; MMS needs more testing |
| Emergency calls (with and without SIM) | ✅ Works (dialer and emergency numbers checked; no real call placed) |
| Encryption (file-based with metadata encryption, as stock) | ✅ Works |
| Wi-Fi, Wi-Fi hotspot | ✅ Works |
| Wi-Fi MAC address same as stock | ✅ Works |
| USB file transfer (MTP) | ✅ Works |
| USB tethering | ✅ Works |
| USB OTG (USB drive, keyboard) | ✅ Works |
| GPS | ✅ Works |
| Bluetooth | ✅ Works |
| Bluetooth address same as stock | ✅ Works |
| Bluetooth tethering | ✅ Works |
| aptX | 🧪 Needs more testing |
| Cameras: front and rear, flash | ✅ Works |
| Video recording: front and rear | ✅ Works |
| Hardware video codecs (H.264, H.265/HEVC, VP9; same list as stock) | ✅ Works |
| Display: e-ink at stock resolution | ✅ Works |
| Display density same as stock | ✅ Works |
| Colour back screen (A10 Ultra, USB-C display) | ✅ Works (mirror of the e-ink, see deviations; camera preview flipped like stock) |
| NFC (reading cards) | ✅ Works |
| Fingerprint, face unlock (straight from the lock image) | ✅ Works |
| IR blaster, SD card | — |
| Accelerometer, proximity, light sensor | ✅ Works |
| Compass, step counter, motion sensors (same sensor list as stock) | ✅ Works |
| Gyroscope, barometer | — (the phone's sensor hub reports none) |
| Battery drain (≈ 15 mA overnight with the lock-screen clock) | ✅ Works |

### Software

| Requirement | Status |
|---|---|
| `userdebug` build, SELinux enforcing, no root (su) shipped, Play Integrity not altered | ✅ |
| Play Integrity, with Google apps installed by the user | ❌ No verdict, not even basic: the phone's secure hardware has no attestation key (apparently never provisioned for this market), which a ROM cannot fix without spoofing. Apps that need it fail, e.g. Google Wallet payments |
| Updates through the LineageOS Updater, LineageOS Recovery | ❌ Not yet: a permanent install is updated with fastboot (see [INSTALL.md](INSTALL.md)) |
| Kernel built from source | ❌ Stock kernel (Hisense has not released the source yet) |
| Stability (no reboots, freezes or stuck screen) | ✅ (24 h run without reboot or freeze) |

### Device features (e-ink)

| Feature | Status |
|---|---|
| E-ink refresh modes (Clear/Balanced/Smooth/Speed), per-app modes, edge enhancement, full refresh | ✅ Works |
| "E-ink" colour style: black and white without greys, thin outlines (default on a fresh setup; otherwise in Wallpaper & style) | ✅ Works in the light theme; 🧪 the dark theme and some dialogs need more testing |
| Faster locking and face unlock, front light on at the button press | ✅ Works; 🧪 behaviour with the phone at your ear in calls needs more testing |
| E-ink lock screen (replaces always-on display): clock, notifications, battery, next alarm, your picture, night pause | ✅ Works (notifications follow Android's lock-screen privacy settings) |
| Now playing on the lock screen (title and artist) | ✅ Works (needs "media on lock screen" and lock screen notifications switched on in Android's settings) |
| Lock screen: day summary, clock updates every 5 or 10 minutes, fade or nothing behind the clock on a picture | 🧪 Needs more testing |
| Side button (click / double / long press, configurable: refresh, modes, front light, flashlight, colour screen, airplane mode, Wi-Fi + hotspot, media, apps…), e-ink quick panel | ✅ Works (flashlight action: 🧪 needs more testing) |
| Quick Settings tiles: e-ink panel, refresh screen | ✅ E-ink panel works; 🧪 refresh screen needs more testing |
| Front light (warm/cold, brightness slider, warmer light at night) | ✅ Works |
| Front light off in bright rooms | ✅ Works with adaptive brightness; 🧪 with manual brightness needs more testing |
| Smooth mode while a camera is in use or a video plays | ✅ Works |
| Charge limit (LineageOS Charging control, Settings → Battery) | ✅ Works at 95 % (held overnight while plugged in); 🧪 stopping at 80 % needs more testing. It holds the level and does not discharge down to the limit. Only while Android runs |
| E-ink page in Settings → Display (default mode, apps with their own mode, side button, lock screen) | ✅ Works |
| Refresh when switching apps, front light for calls, picture when switched off | 🧪 Needs more testing |

### Deviations from stock

- **Loudspeaker volume during calls:** the volume steps do not change the level. Same on stock (vendor bug);
  the earpiece volume works.
- **eSIM:** not supported (the phone's firmware offers none, same as stock).
- **Colour back screen:** shows the e-ink layout scaled down instead of its own home screen, and turns off when
  the phone is locked (stock can keep it lit). The e-ink is off while the colour screen is active, as on stock.
- **Always-on display** is replaced by the e-ink lock screen (a still image, like stock).

## Downloads

Releases are published under [Releases](../../releases) with SHA-256 checksums. Try each release with DSU
first (LineageOS without touching your partitions). From Beta 7 on, a release can also be installed
permanently on slot a; this is **experimental**. See [INSTALL.md](INSTALL.md) for both.

## Support the project

[Ko-fi](https://ko-fi.com/sploutchy)

## Reporting bugs and asking for features

See [CONTRIBUTING.md](CONTRIBUTING.md). Please use the issue templates.

## Credits and licences

LineageOS and AOSP (Apache 2.0 and others). Device tree code in this repository: Apache 2.0 unless stated
otherwise. Proprietary Qualcomm/Hisense components are **not** part of this repository; they are extracted from
your own phone (see `vendor/hisense/HNR667N/extract-files.py`).
