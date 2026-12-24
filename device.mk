#
# Hisense A10 (HNR667N): device-specific system-side pieces
#
# The comment above each block says why it is needed.
#

DEVICE_PATH := device/hisense/HNR667N

# Overlays: set in lineage_HNR667N.mk (the top product file) so they take
# precedence over LineageOS's product overlays.

# Telephony: stock sets this in its system build.prop, which a GSI replaces.
# Without it the modem only gets 2G/3G (allowedNetworkTypes=50055) and finds
# no LTE/NR network. 26 = NR/LTE/TDSCDMA/CDMA/EVDO/GSM/WCDMA (global).
PRODUCT_SYSTEM_PROPERTIES += \
    ro.telephony.default_network=26,26

# Debug (DSU test) builds: no setup wizard, so the test system is usable straight
# away from adb (release builds keep the wizard).
ifeq ($(WITH_ADB_INSECURE),true)
PRODUCT_PRODUCT_PROPERTIES += \
    ro.setupwizard.mode=DISABLED
# ...and gesture navigation as default there (normally chosen in the wizard)
PRODUCT_PACKAGE_OVERLAYS += $(DEVICE_PATH)/overlay-debug
endif

# Optional local additions for your own test builds (not part of this repo).
-include $(DEVICE_PATH)/local/test-build.mk

# Device identity: stock's property source order (same as LineageOS FP6); the stock device
# names and fingerprint come from PRODUCT_BUILD_PROP_OVERRIDES in lineage_HNR667N.mk, and the
# attestation IDs (checked against the provisioned keybox) are set explicitly.
PRODUCT_SYSTEM_PROPERTIES += \
    ro.product.property_source_order=odm,vendor,product,system_ext,system
PRODUCT_BRAND_FOR_ATTESTATION := Hisense
PRODUCT_DEVICE_FOR_ATTESTATION := HNR667N
PRODUCT_MANUFACTURER_FOR_ATTESTATION := Hisense
PRODUCT_MODEL_FOR_ATTESTATION := HNR667N
PRODUCT_NAME_FOR_ATTESTATION := HNR667N

# Colour screen: EinkService enables it itself when it connects, so SystemUI's "mirror this
# display?" dialog only appears for other external displays (monitors, capture devices).

# Video recording: Hisense disables UBWC in gralloc for the e-ink panel
# (init.qcom.early_boot.sh: vendor.gralloc.disable_ubwc 1), but the video encoder still
# requests UBWC input buffers, so CamX sized them for UBWC, got linear ones and aborted.
# Needs patches/frameworks_av/0001-CCodec-optionally-drop-the-UBWC-flag-*.patch.
PRODUCT_SYSTEM_PROPERTIES += \
    ro.media.c2.strip_ubwc_input_usage=true

# Hisense's platform key (stock framework-res, IWlanService, CneApp, ...): vendor apps signed with it get
# platform signature permissions again (Wi-Fi calling needs them for IWLAN/CNE).
# Needs patches/frameworks_base/0002-Optionally-trust-the-vendor-platform-key-*.patch.
PRODUCT_SYSTEM_PROPERTIES += \
    ro.pm.vendor_platform_cert=7ed60931768122a92cea68dc9a253165c25e5cb01621865b26c5736bd50c91de

# The same vendor apps are exempt from hidden-API checks on stock (platform-signed); IWlanService
# needs it for Wi-Fi calling (DataProfileInfo). See sysconfig/hisense-vendor-hiddenapi.xml.
PRODUCT_COPY_FILES += \
    $(DEVICE_PATH)/sysconfig/hisense-vendor-hiddenapi.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/sysconfig/hisense-vendor-hiddenapi.xml

# Camcorder profiles for our SoC variant (the vendor sets ro.media.xml_variant.codecs=_volcano_v0
# but not the profiles variant; without it the generic media_profiles.xml lacks 4K/high-speed).
# Same as LineageOS FP6 (volcano), which sets _volcano_v1 for its SKU.
PRODUCT_SYSTEM_PROPERTIES += \
    ro.media.xml_variant.profiles=_volcano_v0

# Qualcomm vendor-enhanced-framework flag, set by the stock (QSSI) system build.prop.
# Without it the vendor camera HAL picks milos_gsi.xml and exposes 0 cameras.
PRODUCT_SYSTEM_PROPERTIES += \
    ro.vendor.qti.va_aosp.support=1

# SELinux (system_ext): the stock vendor policy expects Qualcomm's QSSI system_ext
# policy (vendor_qtelephony app domain for IMS, vendor_exported_*_prop for the
# va_aosp/va_odm flags, ...). LineageOS ships it as device/qcom/sepolicy (QSSI 16).
include device/qcom/sepolicy/SEPolicy.mk
# Plus labels the stock system_ext had that the QSSI policy does not: Hisense types the stock
# vendor policy uses through versioned names (<type>_34_0), e.g. the diag calibration
# partition (camera/audio/sensors), /sys/debug_control, /kdebuginfo (e-ink bitmap mode).
SYSTEM_EXT_PUBLIC_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/public
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(DEVICE_PATH)/sepolicy/private
BOARD_SYSTEM_EXT_SEPOLICY_PREBUILT_DIRS += $(DEVICE_PATH)/sepolicy

# Mount points the stock vendor's init.target.rc mounts partitions on (stock system root has them)
BOARD_ROOT_EXTRA_FOLDERS += kdebuginfo phonelog

# No LineageOS Updater: it installs OTAs into the empty slot b, which would brick the phone.
# Its own module (no-updater/) so that dropping or renaming another module cannot bring it back.
PRODUCT_PACKAGES += \
    hnr667n-no-updater

# E-ink service, started inside system_server through
# config_deviceSpecificSystemServices. system_server is the domain the stock
# vendor SELinux policy lets write the epd_* and front-light nodes.
PRODUCT_PACKAGES += \
    hisense-eink-services \
    EinkPanel

# LineageOS Charging control (Settings > Battery) on the system side: Hisense's
# /sys/debug_control/charging_stopped node, see health/ChargingControl.cpp.
PRODUCT_PACKAGES += \
    hisense.lineage.health-service

PRODUCT_SYSTEM_SERVER_JARS += \
    hisense-eink-services

# Qualcomm QSPA flags (stock system_ext qspa_default.rc); needed by the IMS apps
PRODUCT_COPY_FILES += \
    $(DEVICE_PATH)/rootdir/init.hnr667n.qspa.rc:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/init/init.hnr667n.qspa.rc

# userdebug quirks of the stock Qualcomm vendor: no diag USB mode, no qmipriod restart loop (see the rc files)
PRODUCT_COPY_FILES += \
    $(DEVICE_PATH)/rootdir/init.hnr667n.usb.rc:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/init/init.hnr667n.usb.rc \
    $(DEVICE_PATH)/rootdir/init.hnr667n.qmipriod.rc:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/init/init.hnr667n.qmipriod.rc

# /kdebuginfo mount for the e-ink lock-screen image (stock system init.rc does the same)
PRODUCT_COPY_FILES += \
    $(DEVICE_PATH)/rootdir/init.hnr667n.kdebuginfo.rc:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/init/init.hnr667n.kdebuginfo.rc

# Bluetooth address as on stock: derived from the Wi-Fi MAC on the persist partition
# (a DSU / factory reset has no factory Bluetooth property on /data). See btaddr/.
PRODUCT_PACKAGES += \
    hnr667n-btaddr
PRODUCT_COPY_FILES += \
    $(DEVICE_PATH)/btaddr/init.hnr667n.btaddr.rc:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/init/init.hnr667n.btaddr.rc

# Incoming SMS: the vendor qcril buffers and drops MT SMS until the Android side reports
# "ATEL UI ready" (sent by stock's QTI framework, not by AOSP). See QcrilUiReady/.
PRODUCT_PACKAGES += \
    QcrilUiReady

# Side button: scan 510 -> KEYCODE_MACRO_1 (handled by com.hisense.a10.eink.KeyHandler)
PRODUCT_COPY_FILES += \
    $(DEVICE_PATH)/keylayout/gpio-keys.kl:$(TARGET_COPY_OUT_SYSTEM)/usr/keylayout/gpio-keys.kl

# QTI IMS (VoLTE). Open-source helper libraries from LineageOS
# (vendor/codeaurora/telephony); Qualcomm's ims.apk and its native libraries are
# proprietary blobs from our own stock image (vendor/hisense/HNR667N).
PRODUCT_PACKAGES += \
    ims-ext-common \
    ims_ext_common.xml \
    qti-telephony-hidl-wrapper \
    qti_telephony_hidl_wrapper.xml \
    qti-telephony-utils \
    qti_telephony_utils.xml

$(call inherit-product, vendor/hisense/HNR667N/HNR667N-vendor.mk)

# ---- Stock system-side settings the stock vendor was built with (FP6 comparison, batch 1) ----
# Values copied from stock build 105 (system, system_ext, product build.prop), same partitions.

# Audio: Qualcomm audio HAL vendor extensions through AudioFlinger's HAL adapter (also set by
# LineageOS FP6, same SoC), VoIP on the voice path, and stock's volume steps/defaults.
PRODUCT_SYSTEM_EXT_PROPERTIES += \
    ro.audio.ihaladaptervendorextension_enabled=true
PRODUCT_SYSTEM_PROPERTIES += \
    use.voice.path.for.pcm.voip=true \
    ro.config.vc_call_vol_steps=6 \
    ro.config.vc_call_vol_default=5 \
    ro.config.media_vol_steps=15 \
    ro.config.media_vol_default=12 \
    ro.config.ring_vol_steps=15 \
    ro.config.ring_vol_default=11 \
    ro.config.alarm_vol_steps=7 \
    ro.config.alarm_vol_default=6 \
    ro.config.notification_vol_steps=7 \
    ro.config.notification_vol_default=4 \
    ro.config.system_vol_steps=7 \
    ro.config.system_vol_default=4

# NFC: secure NFC (stock)
PRODUCT_SYSTEM_PROPERTIES += \
    persist.nfc.secure_nfc=true

# Bluetooth profiles as stock (incl. tethering PAN, SIM access, PBAP SIM, MAP, HID host).
# aptX voice (super-wideband calls) as stock: AOSP's stack reads both props (bta_ag_swb_aptx.cc).
# Not taken: LE audio offload.
PRODUCT_PRODUCT_PROPERTIES += \
    bluetooth.device.class_of_device=90,2,12 \
    bluetooth.profile.a2dp.source.enabled=true \
    bluetooth.profile.avrcp.controller.enabled=true \
    bluetooth.profile.avrcp.target.enabled=true \
    bluetooth.profile.bas.client.enabled=true \
    bluetooth.profile.gatt.enabled=true \
    bluetooth.profile.hfp.ag.enabled=true \
    bluetooth.profile.hid.device.enabled=false \
    bluetooth.profile.hid.host.enabled=true \
    bluetooth.profile.map.server.enabled=true \
    bluetooth.profile.opp.enabled=true \
    bluetooth.profile.pan.nap.enabled=true \
    bluetooth.profile.pan.panu.enabled=true \
    bluetooth.profile.pbap.server.enabled=true \
    bluetooth.profile.pbap.sim.enabled=true \
    bluetooth.hfp.codec_aptx_voice.enabled=true \
    bluetooth.hfp.swb.aptx.power_management.enabled=true \
    bluetooth.profile.sap.server.enabled=true

# More stock system-side settings (compared with the stock build 105).
# Qualcomm time daemon (network/RTC time), remote key provisioning (the vendor KeyMint has
# IRemotelyProvisionedComponent), stock audio/media tuning.
PRODUCT_SYSTEM_PROPERTIES += \
    persist.timed.enable=true \
    media.aac_51_output_enabled=true \
    media.stagefright.thumbnail.prefer_hw_codecs=true \
    ro.media.recorder-max-base-layer-fps=60 \
    tunnel.audio.encode=true
PRODUCT_PRODUCT_PROPERTIES += \
    remote_provisioning.enable_rkpd=true \
    remote_provisioning.hostname=remoteprovisioning.googleapis.com \
    aaudio.hw_burst_min_usec=2000 \
    aaudio.mmap_exclusive_policy=2 \
    aaudio.mmap_policy=2 \
    af.fast_track_multiplier=1 \
    audio.deep_buffer.media=true \
    audio.offload.min.duration.secs=30 \
    audio.offload.video=true \
    audio.sys.mute.latency.factor=2 \
    audio.sys.noisy.broadcast.delay=500 \
    audio.sys.offload.pstimeout.secs=3 \
    audio.sys.routing.latency=0 \
    audio.timecheck.timeout_duration_ms=8000 \
    media.stagefright.audio.deep=false \
    ro.af.client_heap_size_kbyte=7168

# Qualcomm data/radio features as stock:
# concurrent data mode, CNE, DPM, AT forwarding, rmnet data aggregation, netmgrd (stock values).
PRODUCT_SYSTEM_PROPERTIES += \
    persist.vendor.data.mode=concurrent \
    persist.vendor.cne.feature=1 \
    persist.vendor.radio.atfwd.start=true \
    persist.data.df.agg.dl_pkt=10 \
    persist.data.df.agg.dl_size=4096 \
    persist.data.df.dev_name=rmnet_usb0 \
    persist.data.df.dl_mode=5 \
    persist.data.df.iwlan_mux=9 \
    persist.data.df.mux_count=8 \
    persist.data.df.ul_mode=5 \
    persist.data.wda.enable=true \
    persist.rmnet.data.enable=true \
    ro.vendor.use_data_netmgrd=true
PRODUCT_SYSTEM_EXT_PROPERTIES += \
    persist.vendor.dpm.feature=11

# SurfaceFlinger as stock: latch buffers before their
# fence signals, no hardware virtual displays (screen recording / mirroring use GPU composition).
PRODUCT_SYSTEM_PROPERTIES += \
    debug.sf.latch_unsignaled=1 \
    debug.sf.enable_hwc_vds=0

# Stock product overlays rebuilt from source (rro_overlays/, generated by
# tools/overlay-to-source.py from the stock APKs; replaces the presigned Hisense blobs).
PRODUCT_PACKAGES += \
    CarrierConfigResCommon_HNR667N \
    CellBroadcastModuleResCommon_HNR667N \
    CellBroadcastResCommon_HNR667N \
    NcmTetheringResCommon_HNR667N \
    NfcResCommon_HNR667N \
    SettingsResCommon_HNR667N \
    TelecommResCommon_HNR667N \
    TelephonyResCommon_HNR667N \
    UwbResCommon_HNR667N \
    WifiResCommon_HNR667N

# Optional Google apps (MindTheGapps, vendor/gapps, not part of this repo): only with
# WITH_GMS=true. Such builds must not be redistributed (Google's licence).
ifeq ($(WITH_GMS),true)
$(call inherit-product-if-exists, vendor/gapps/arm64/arm64-vendor.mk)
endif
