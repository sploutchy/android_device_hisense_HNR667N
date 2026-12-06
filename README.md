# LineageOS for the Hisense A10 / A10 Ultra (HNR667N)

Unofficial LineageOS 23.2 (Android 16) for the Hisense A10 e-ink phone (Qualcomm QCM6690), built on top of the
phone's stock vendor and kernel (build 105).

> **Unofficial, experimental, use at your own risk.** You need an unlocked bootloader. Read
> [INSTALL.md](INSTALL.md) completely, including the no-gos, before flashing anything.

## Status

| Feature | Status |
|---|---|
| E-ink display: refresh modes (Clear/Balanced/Smooth/Speed), per-app modes, edge enhancement, full refresh | ✅ Works |
| E-ink lock screen (replaces always-on display): clock, notifications, battery, your picture, night pause | ✅ Works |
| Side button (click / double / long press, configurable), e-ink quick panel | ✅ Works |
| Front light (warm/cold, brightness slider) | ✅ Works |
| Touch, fingerprint, face unlock, both cameras, Wi-Fi, Bluetooth, audio, sensors | ✅ Works |
| Fingerprint and face unlock straight from the lock image (no Android lock screen in between; PIN entry directly if the face isn't recognised) | ✅ Works |
| Mobile data 5G/LTE, VoLTE calls | ✅ Works (tested on one European carrier) |
| Colour back screen (A10 Ultra): switch e-ink ↔ colour (the e-ink is off meanwhile), back to the e-ink on lock | ✅ Works (the colour screen mirrors the e-ink layout, scaled down) |
| Standby battery life (≈ 15 mA overnight with the lock-screen clock) | ✅ Works |
| SMS, Wi-Fi calling, GPS, NFC, tethering, USB-C audio and USB OTG, Bluetooth audio | 🧪 Needs more testing |
| Banking apps / Play Integrity | 🧪 Needs more testing (strong integrity is not expected with an unlocked bootloader) |
| Loudspeaker volume during calls: the volume steps do not change the level | ❌ Doesn't work (vendor bug) |
| Colour screen staying lit while the phone is locked (stock option) | ❌ Not available |
| eSIM | ❌ Not supported (the phone's firmware offers none, same as stock) |

## Downloads

Releases are published under [Releases](../../releases) with SHA-256 checksums. **Beta releases are for DSU
only** (try LineageOS without touching your partitions, see [INSTALL.md](INSTALL.md)).

## Support the project

[Ko-fi](https://ko-fi.com/sploutchy)

## Reporting bugs and asking for features

See [CONTRIBUTING.md](CONTRIBUTING.md). Please use the issue templates.

## Credits and licences

LineageOS and AOSP (Apache 2.0 and others). Device tree code in this repository: Apache 2.0 unless stated
otherwise. Proprietary Qualcomm/Hisense components are **not** part of this repository; they are extracted from
your own phone (see `vendor/hisense/HNR667N/extract-files.py`).
