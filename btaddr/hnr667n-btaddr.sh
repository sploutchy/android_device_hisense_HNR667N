#!/system/bin/sh
# Hisense A10 (HNR667N): Bluetooth address as on stock.
#
# Stock: a factory tool (/vendor/bin/diag_ext) stores the Bluetooth address in two persistent
# properties on /data (persist.sys.bt.addr, persist.vendor.service.bdroid.bdaddr); the
# Qualcomm Bluetooth HAL reads the latter and writes it into the controller. A DSU (or a factory
# reset) has a fresh /data without them, so Android falls back to a generated address.
#
# The Wi-Fi MAC on the persist partition survives both, and on stock the Bluetooth address is the
# Wi-Fi MAC minus one. init copies the file (system code may not read /mnt/vendor), this script
# sets persist.sys.bt.addr, and init.hnr667n.btaddr.rc passes it on to the vendor property.
f=/data/misc/hnr667n/wlan_mac.bin
[ -r "$f" ] || exit 0
m=$(sed -n 's/^Intf0MacAddress=\([0-9A-Fa-f]\{12\}\).*$/\1/p' "$f" | head -n 1 | tr A-F a-f)
[ ${#m} -eq 12 ] || exit 0
last=$((16#${m:10:2}))
# Wi-Fi = Bluetooth + 1 with no carry on stock; do not guess otherwise.
[ $last -gt 0 ] || exit 0
addr=$(printf '%s:%s:%s:%s:%s:%02x' ${m:0:2} ${m:2:2} ${m:4:2} ${m:6:2} ${m:8:2} $((last - 1)))
[ "$(getprop persist.sys.bt.addr)" = "$addr" ] || setprop persist.sys.bt.addr "$addr"
