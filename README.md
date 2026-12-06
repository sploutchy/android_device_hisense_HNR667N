# LineageOS for the Hisense A10 / A10 Ultra (HNR667N)

Unofficial LineageOS 23.2 (Android 16) for the Hisense A10 e-ink phone (Qualcomm QCM6690), built on top of the
phone's stock vendor and kernel (build 105).

> **Unofficial, experimental, use at your own risk.** You need an unlocked bootloader. Read
> [INSTALL.md](INSTALL.md) completely, including the no-gos, before flashing anything.

## Status

| Area | Status |
|---|---|
| E-ink display, refresh modes (Clear/Balanced/Smooth/Speed), per-app modes, edge enhancement, full refresh | ✅ |
| Side button (click / double / long press, configurable), e-ink quick panel | ✅ |
| Front light (warm/cold, brightness slider) | ✅ |
| Touch, fingerprint (power button), both cameras, Wi-Fi, Bluetooth, audio, sensors | ✅ |
| Mobile data 5G/LTE, VoLTE calls | ✅ (tested on one European carrier) |
| Colour back screen (A10 Ultra): switch e-ink ↔ colour, mirroring | ✅ basic |
| Face unlock (enrolment and unlock) | ✅ |
| E-ink lock screen (replaces AOD): clock, notifications, battery, night pause; drawn while the display is off (own picture: testing) | ✅ |
| Fingerprint / face unlock straight from the lock image, without a keyguard flash | testing |
| Battery life / standby | ✅ ≈ 15 mA overnight with the lock-screen clock (≈ 11 days standby) |
| See [TODO.md](TODO.md) | |

## Downloads

Releases are published under [Releases](../../releases) with SHA-256 checksums. **Beta releases are for DSU
only** (try LineageOS without touching your partitions, see [INSTALL.md](INSTALL.md)). Images for a permanent
install (`system` + `vbmeta_system`, slot a) will follow once the betas are stable.

## Support the project

[Ko-fi](https://ko-fi.com/sploutchy)

## Reporting bugs and asking for features

See [CONTRIBUTING.md](CONTRIBUTING.md). Please use the issue templates.

## Credits and licences

LineageOS and AOSP (Apache 2.0 and others). Device tree code in this repository: Apache 2.0 unless stated
otherwise. Proprietary Qualcomm/Hisense components are **not** part of this repository; they are extracted from
your own phone (see `vendor/hisense/HNR667N/extract-files.py`).
