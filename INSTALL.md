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

> **Your saved fingerprints may be removed.** After a DSU test, the fingerprint of the installed system was gone and
> had to be added again; PIN, face unlock, apps and data were still there. Know your PIN, pattern or password before
> you start. Skip the screen lock, fingerprint and face in the DSU system, and never accept an offer to erase data.

## Permanent install (slot a) `WRITE` — experimental

Replaces the stock Android on slot a and **wipes your data** (new system, new encryption). This has not
been extensively tested; please report how it went.

**Before you start**
- Test the same release with DSU first.
- Keep your own copies of the stock build 105 images you will need to go back: `system` (from the stock
  `super` image) and `vbmeta_system`. Without them there is no way back to stock.
- `init_boot` must be stock (no Magisk). If you patched it, flash your stock `init_boot_a` first.
- Battery above 50 %, colour back screen (Ultra) detached.
- From the release: the DSU zip (unzip it: it contains `system.img`), `vbmeta_system.img` and `SHA256SUMS`.
  Check them with `sha256sum -c SHA256SUMS` before you unzip.

**Steps**
1. `adb reboot bootloader`, or with the keys: phone off, USB unplugged, hold **Volume up**, plug the USB cable
   in and keep holding about 15 seconds. The e-ink screen shows nothing in fastboot; check with
   `fastboot devices`. `fastboot getvar current-slot` must say `a`; if not, stop.
2. `fastboot reboot fastboot` (fastbootd; `fastboot getvar is-userspace` says `yes`), then
   `fastboot flash system system.img`. This writes the logical `system_a`.
3. `fastboot reboot bootloader` (`is-userspace` says `no`), then
   `fastboot flash vbmeta_system_a vbmeta_system.img`. A "Failed to fetch … super" message before the
   flash is harmless.
4. `fastboot -w`, then `fastboot reboot`. The phone may start in stock recovery with "Can't load Android
   system" (fastboot cannot format `metadata` on this phone): choose **Factory data reset**, then it boots.
   The first boot takes a few minutes.

Only ever slot a: never `--slot=all`, never `--set-active`, never relock the bootloader.

## Back to stock `WRITE`

Flash your own stock `system` (fastbootd, step 2) and stock `vbmeta_system` (bootloader, step 3), then
`fastboot -w` and reboot (factory reset in recovery if asked).

## Updates

Flash the new release's `system.img` and `vbmeta_system.img` with steps 1–3 and reboot, **without**
`fastboot -w`: your data stays. This works between releases from this page (same signing keys); switching to
or from a build you made yourself needs the wipe. Do not use the LineageOS Updater (it would write to slot b;
it is left out of these builds).
