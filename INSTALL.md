# Installing

**Read everything first.** Steps that write to the phone are marked `WRITE`.

## No-gos (can brick the phone permanently; there is no public EDL/firehose loader for this phone)

- Never flash firmware partitions (`xbl`, `abl`, `tz`, `hyp`, `aop`, `devcfg`, `modem`, `persist`, …).
- Never use `--slot=all`, never switch to slot b (it is empty on these phones).
- Never relock the bootloader (`fastboot flashing lock`) with anything but untouched stock software.
- Never install modified OTA zips through the stock updater, never `adb reboot edl` on a working phone.
- Never flash images from another build/model.

## Requirements

- Unlocked bootloader, stock build **105** (check `getprop ro.build.display.id`).
- A full backup of your own phone, `adb` and `fastboot` (platform-tools) on your computer.
- Test the release first with DSU (below) — it changes nothing on your partitions.

## Try it without flashing: DSU (recommended first)

1. `adb push lineage-…-HNR667N-dsu.zip /sdcard/Download/gsi.zip`
2. `adb shell setprop persist.sys.fflag.override.settings_dynamic_system true`
3. `adb shell am start-activity -n com.android.dynsystem/com.android.dynsystem.VerificationActivity -a android.os.image.action.START_INSTALL -d file:///storage/emulated/0/Download/gsi.zip --el KEY_USERDATA_SIZE 8589934592`
4. Confirm on the phone, then "Restart" in the notification. A normal reboot returns to stock.

## Permanent install (slot a) `WRITE`

Wipes your data (new system, new encryption).

1. Hard reboot into fastboot: power off, hold **Volume down + Power**. `fastboot getvar current-slot` must say `a`.
2. `fastboot reboot fastboot` (fastbootd), then `fastboot flash system system.img`.
3. `fastboot reboot bootloader`, then `fastboot flash vbmeta_system_a vbmeta_system.img`.
4. `fastboot -w`, then `fastboot reboot`.

## Back to stock `WRITE`

Flash your own backed-up stock `system` (fastbootd) and `vbmeta_system_a` (bootloader), then `fastboot -w`.

## Updates

Flash the new `system.img` and `vbmeta_system.img` the same way (steps 1–3, without `-w`). Do not use the
LineageOS Updater (it would write to slot b).
