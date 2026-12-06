# To-do

## Open
- [x] Battery life / deep sleep measurement (≈ 15 mA overnight with the lock screen)
- [ ] Biometric unlock from the lock image without a keyguard frame (framework patches, testing)
- [ ] Loudspeaker volume during calls (compare with stock)
- [ ] Mobile data, Wi-Fi calling, GPS, NFC, USB-C audio, Bluetooth audio: full test
- [ ] Colour screen: freeze the e-ink with a picture while the colour screen is active (bitmap mode)
- [ ] `KmInstallKeybox` crash at boot (key attestation)
- [ ] Release builds signed with own keys, `vbmeta_system` for permanent install
- [ ] Updates without wiping data (sideload/OTA that never touches slot b)
- [ ] Full device tree (vendor/boot images, LineageOS recovery)

## Not planned (stay close to default LineageOS)
- Hisense apps and online lock-screen content (motto, poetry, words, reading)
- Framework patches beyond what the hardware needs (small, off unless the device overlay enables them; no signature spoofing)

## No-gos for development
- No firmware partition writes, no slot b, no relocking (see INSTALL.md)
- No proprietary blobs or personal data in git
