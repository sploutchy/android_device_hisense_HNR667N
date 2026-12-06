#
# Hisense A10 (HNR667N)
#
# Stage 1: a GSI-based product. It builds the same kind of system image as
# lineage_gsi_arm64 (tested on the phone with DSU on top of the stock vendor),
# plus the device-specific pieces in device.mk. A full device tree (vendor
# prebuilts, boot images, partitions) comes later.
#

# gsi_release.mk only sets this for product names matching lineage_gsi_%; it
# disables AOSP's aosp_system_image module (which needs apps LineageOS lacks).
BUILDING_LINEAGE_GSI := true

# Our overlays first: the top product file's own PRODUCT_PACKAGE_OVERLAYS come before
# inherited ones, so they win over LineageOS's (e.g. default_wallpaper). Must be a
# product overlay: DEVICE_PACKAGE_OVERLAYS end up in the vendor partition, which
# stays stock under DSU.
PRODUCT_PACKAGE_OVERLAYS += device/hisense/HNR667N/overlay

$(call inherit-product, vendor/lineage/build/target/product/lineage_gsi_arm64.mk)
$(call inherit-product, device/hisense/HNR667N/device.mk)

PRODUCT_NAME := lineage_HNR667N
PRODUCT_DEVICE := generic_arm64
PRODUCT_BRAND := Hisense
PRODUCT_MANUFACTURER := Hisense
PRODUCT_MODEL := HNR667N

# Report the stock build identity (as LineageOS devices do, e.g. FP6): stock 105 fingerprint and
# description, device/product names HNR667N instead of the GSI's generic_arm64.
PRODUCT_BUILD_PROP_OVERRIDES += \
    BuildDesc="qssi_64-user 16 BQ2A.260225.001-BP2A.250705.008 105 release-keys" \
    BuildFingerprint=Hisense/HNR667N/HNR667N:16/BQ2A.260225.001-BP2A.250705.008/105:user/release-keys \
    DeviceName=HNR667N \
    DeviceProduct=HNR667N \
    SystemDevice=HNR667N \
    SystemName=HNR667N

PRODUCT_GMS_CLIENTID_BASE := android-hisense
