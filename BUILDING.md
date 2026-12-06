# device/hisense/HNR667N

LineageOS 23.2 device tree for the Hisense A10 (HNR667N, QCM6690 "volcano"/Milos).

## Stage 1 (now): GSI-based product, tested with DSU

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
| Debug only (`WITH_ADB_INSECURE=true`) | `device.mk`, `overlay-debug/` | no setup wizard, gesture navigation default |

### Settings used by the service (adb: `settings put system <key> <value>`)

`hisense_eink_mode` (1/3/6/9) · `hisense_eink_app_modes` (pkg:mode,…) · `hisense_eink_app_enhance` (pkg,…) ·
`hisense_light_warmth` (1–36) · `hisense_light_off` (0/1) · `hisense_eink_clear` (any new value) ·
`hisense_back_screen` (0/1, colour screen active) · `hisense_key_click|double|long` (action) · `hisense_key_app`.
Log: `adb logcat -s HisenseEink HisenseEinkKey`.

## Build

The build system does not follow symlinks when looking for products, so both trees are copied into the source
tree before each build:

```
# this repository = device/hisense/HNR667N, its vendor/ folder = vendor/hisense/HNR667N
rsync -a --delete --exclude vendor <this repo>/ ~/android/lineage/device/hisense/HNR667N/
rsync -a --delete <this repo>/vendor/ ~/android/lineage/vendor/hisense/HNR667N/
python3 ~/android/lineage/vendor/hisense/HNR667N/extract-files.py <extracted stock partitions>
# framework patches (once per repo sync); each one is off unless the device overlay enables it:
#   frameworks/av     video recording (UBWC flag on input surfaces)
#   frameworks/base   biometric unlock from the e-ink lock image without a keyguard frame
#   packages/apps/Settings  face enrolment preview rendered by the face HAL
git -C ~/android/lineage/frameworks/av am <this repo>/patches/frameworks_av/*.patch
git -C ~/android/lineage/frameworks/base am <this repo>/patches/frameworks_base/*.patch
git -C ~/android/lineage/packages/apps/Settings am <this repo>/patches/packages_apps_Settings/*.patch
cd ~/android/lineage && source build/envsetup.sh
export WITH_ADB_INSECURE=true      # debug builds for DSU testing only
lunch lineage_HNR667N-bp4a-userdebug
m -j8 systemimage                  # then zip -0 system.img for DSU
```

Quick iteration: `m EinkPanel` + `adb install -r` updates the panel app without a new image.

## Next

Colour screen fine-tuning (mirroring vs. switching UX, touch), release build (own keys, non-debug, OTA),
then stage 2: full device tree with vendor prebuilts and boot images.
