#
# Hisense A10 (HNR667N) proprietary blobs (from our own stock build 105).
#

PRODUCT_SOONG_NAMESPACES += \
    vendor/hisense/HNR667N

# QTI IMS (VoLTE)
PRODUCT_PACKAGES += \
    ims \
    qcrilmsgtunnel \
    QtiTelephonyService \
    telephony_system-ext_privapp-permissions-qti
