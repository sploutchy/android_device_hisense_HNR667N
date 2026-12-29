# device/hisense/HNR667N

LineageOS 23.2 device tree for the Hisense A10 (HNR667N, QCM6690 "volcano"/Milos).

## How it is built: GSI-based product on the stock vendor

`lineage_HNR667N` inherits `lineage_gsi_arm64` and adds what the stock vendor/kernel (build 105) expect from
the stock (QSSI) system. It builds a system image that is installed with DSU (Dynamic System Updates) on top
of the stock vendor, so nothing is flashed and a reboot returns to stock. Proprietary pieces taken from our
own stock image are listed in `vendor/` (file list only in git; blobs via `extract-files.py` from your own phone).

### What is where

| Piece | Where | Why |
|---|---|---|
| E-ink service (`hisense-eink-services`) | `eink/`, started via `config_deviceSpecificSystemServices` | forces GPU composition (Hisense's composer only sees GPU-composed frames), e-ink modes incl. per-app modes and the enhance flag, front light from the brightness slider (Hisense warm/cold tables), colour-screen switching, animations off on first boot, light theme |
| Side button (`KeyHandler`) | `eink/`, loaded via LineageOS `config_deviceKeyHandlerLibs/Classes`; `keylayout/gpio-keys.kl` (scan 510 → `MACRO_1`) | click / double / long press, each configurable |
| Quick panel + "Side button" settings (`EinkPanel`) | `EinkPanel/` | front light, colour temperature, per-app mode, enhance, refresh, colour screen, side-button actions |
| `ro.telephony.default_network=26,26` | `device.mk` | otherwise the modem only gets 2G/3G |
| `ro.vendor.qti.va_aosp.support=1` | `device.mk` | otherwise the camera HAL loads its GSI config with 0 cameras |
| QSPA modem/nav flags | `rootdir/init.hnr667n.qspa.rc` | Qualcomm's IMS apps require `ro.boot.vendor.qspa.modem=enabled` |
| Qualcomm system_ext SELinux policy | `include device/qcom/sepolicy/SEPolicy.mk` | IMS app domain `vendor_qtelephony`, va_* property types, ... |
| `FocalFingerprintService` label | `sepolicy/private/service_contexts` | otherwise the fingerprint HAL crashes |
| VoLTE / VT / WFC capable device | `overlay/` (framework) | otherwise telephony disables IMS |
| IMS (`ims.apk`, `qcrilmsgtunnel`, `QtiTelephonyService`, libs, privapp xml), carrier/telephony RROs | `vendor/hisense/HNR667N` | VoLTE, carrier configs, call audio (IQcRilAudio) |
| ims-ext-common, qti-telephony-* | LineageOS source (`vendor/codeaurora/telephony`) | IMS helper libraries |
| No LineageOS Updater (`hnr667n-no-updater`) | `no-updater/` | the Updater installs OTAs into the empty slot b, which doesn't boot; its own module so the Updater can't come back by accident |
| Incoming SMS (`QcrilUiReady`) | `QcrilUiReady/` | the vendor qcril holds back incoming SMS until the system reports "ATEL UI ready", which stock's QTI framework sends and AOSP doesn't |
| Charging control (`hisense.lineage.health-service`) | `health/`, `sepolicy/private/hisense_health.te` | LineageOS's charge limit (Settings → Battery) needs a `vendor.lineage.health` service, which the stock vendor doesn't have; ours writes Hisense's `/sys/debug_control/charging_stopped` |
| "E-ink" colour style | `overlay/` (framework, SystemUI, Settings, Launcher3), `patches/` | light greys are dithered on the panel: pure black and white surfaces with thin outlines. Default on a fresh setup (`theming_defaults`); also in Wallpaper & style |
| Emergency dialer colours | `overlay/packages/services/Telephony` | readable "Emergency information" card in the dark theme |
| Debug only (`WITH_ADB_INSECURE=true`) | `device.mk`, `overlay-debug/` | no setup wizard, gesture navigation default |

### Settings used by the service (adb: `settings put system <key> <value>`)

`hisense_eink_mode` (1/3/6/9) · `hisense_eink_app_modes` (pkg:mode,…) · `hisense_eink_app_enhance` (pkg,…) ·
`hisense_light_warmth` (1–36) · `hisense_light_off` (0/1) · `hisense_light_night` (0/1) · `hisense_light_lux_off` (0 or lux) · `hisense_eink_auto_smooth` (0/1) · `hisense_eink_clear` (any new value) ·
`hisense_light_early`, `hisense_lock_early`, `hisense_lock_keep_open`, `hisense_panel_early` (0/1, faster lock and unlock, default 1) ·
`hisense_back_screen` (0/1, colour screen active) · `hisense_key_click|double|long` (action) · `hisense_key_app`.
The settings are device-wide: the service, the panel and the side button always use those of the device owner
(user 0), also when another user is in front. Log: `adb logcat -s HisenseEink HisenseEinkKey`.

## Build

The build system does not follow symlinks when looking for products, so both trees are copied into the source
tree before each build:

```
# this repository = device/hisense/HNR667N, its vendor/ folder = vendor/hisense/HNR667N
rsync -a --delete --exclude vendor <this repo>/ ~/android/lineage/device/hisense/HNR667N/
rsync -a --delete <this repo>/vendor/ ~/android/lineage/vendor/hisense/HNR667N/
python3 ~/android/lineage/vendor/hisense/HNR667N/extract-files.py <extracted stock partitions>
# patches (once per repo sync; re-apply when a patch here changes). The framework and Settings
# patches are off unless the device config enables them (the SystemUI shade one only acts on a
# mirroring display); the Aperture one only acts while hisense_back_screen = 1:
#   frameworks/av     video recording (UBWC flag on input surfaces)
#   frameworks/base   biometric unlock from the e-ink lock image without a keyguard frame;
#                     vendor apps signed with Hisense's platform key keep their signature
#                     permissions (Wi-Fi calling); notification shade stays off the colour screen;
#                     outlines instead of greys in SystemUI
#   frameworks/libs/systemui, packages/apps/ThemePicker   the "E-ink" colour style
#   packages/apps/Dialer    REQUIRED with the E-ink style: without it the Phone app crashes on every
#                     call, because it takes pure white for "no colour set"
#   packages/apps/DeskClock, packages/apps/DocumentsUI    Clock and Files follow the light theme
#   packages/apps/Settings  face enrolment preview rendered by the face HAL
#   packages/apps/Aperture  camera preview flipped on the colour screen, like the stock camera
git -C ~/android/lineage/frameworks/av am <this repo>/patches/frameworks_av/*.patch
git -C ~/android/lineage/frameworks/base am <this repo>/patches/frameworks_base/*.patch
git -C ~/android/lineage/frameworks/libs/systemui am <this repo>/patches/frameworks_libs_systemui/*.patch
for app in DeskClock Dialer DocumentsUI ThemePicker; do
  git -C ~/android/lineage/packages/apps/$app am <this repo>/patches/packages_apps_$app/*.patch
done
git -C ~/android/lineage/packages/apps/Settings am <this repo>/patches/packages_apps_Settings/*.patch
git -C ~/android/lineage/packages/apps/Aperture am <this repo>/patches/packages_apps_Aperture/*.patch
cd ~/android/lineage && source build/envsetup.sh
export WITH_ADB_INSECURE=true      # debug builds for DSU testing only
lunch lineage_HNR667N-bp4a-userdebug
m -j8 systemimage                  # then zip -0 system.img for DSU
# before installing: does the e-ink service fit the shrunk framework in the image? (needs debugfs)
python3 <this repo>/tools/check-image-linkage.py <out>/system.img
```

Quick iteration: `m EinkPanel` + `adb install -r` updates the panel app without a new image.

## Google apps for your own build (MindTheGapps)

Builds with Google apps are for your own phone only: Google's apps may not be redistributed, so releases here
never contain them, and there is no custom recovery to add them later.

```
git clone -b baklava https://gitlab.com/MindTheGapps/vendor_gapps.git ~/android/lineage/vendor/gapps
cd ~/android/lineage && source build/envsetup.sh
export WITH_GMS=true               # device.mk then inherits vendor/gapps/arm64/arm64-vendor.mk
lunch lineage_HNR667N-bp4a-userdebug
m -j8 systemimage
```

Sign it with your own release keys if you want to install it permanently and update it later without a wipe
(updates need the same keys). Changing environment variables such as `WITH_GMS` reconfigures the build; the
next build takes longer.

## vbmeta_system.img for a permanent install

The stock `vbmeta` chains `vbmeta_system` to the public AOSP test key, so a new `vbmeta_system.img` that
describes your `system.img` can be signed with that key. The other descriptors come from your own stock
build 105 images (`product_a`, `system_ext_a`, `pvmfw_a`, unchanged); the rollback index is the stock value:

```
H=~/android/lineage/out/host/linux-x86/bin
KEY=~/android/lineage/external/avb/test/data/testkey_rsa2048.pem
$H/avbtool make_vbmeta_image --output vbmeta_system.img \
  --algorithm SHA256_RSA2048 --key $KEY --rollback_index 1764892800 \
  --include_descriptors_from_image <out>/system.img \
  --include_descriptors_from_image <stock>/product_a.img \
  --include_descriptors_from_image <stock>/system_ext_a.img \
  --include_descriptors_from_image <stock>/pvmfw_a.img
```

Check it with `avbtool verify_image --image vbmeta_system.img --key $KEY`, with `system.img`, `product.img`,
`system_ext.img` and `pvmfw.img` next to it.
