libLyrebird.so for MeshChat 0.5.5 (Tor bridges)
================================================

What this is
------------
The pluggable-transport executable MeshChat needs for Tor bridges
(obfs4 / Snowflake / WebTunnel / meek). One file covers all of them.
It is NOT baked into the 0.5.5 zip on purpose: first test bridges
WITHOUT it (bridges ON should fail closed with a "file missing"
message, never connect direct), then add it and test for real.

Source (official Tor Project only)
----------------------------------
Tor Browser for Android, version 16.0.4 (newest stable at time of
download, 2026-12-12), aarch64 APK:
https://dist.torproject.org/torbrowser/16.0.4/tor-browser-android-aarch64-16.0.4.apk

Extracted from inside that APK at:
lib/arm64-v8a/libLyrebird.so

Verification
------------
APK size:    115,526,063 bytes
APK sha256:  3d451868886e53a6443605b2cee6f782c61c84343b023f9ef0eb9220a1adc00a
             (matches Tor's published sha256sums-signed-build.txt for 16.0.4)

libLyrebird.so size:   18,362,656 bytes
libLyrebird.so sha256: 7386c845289e1df7ac0f8c143b9492e04d215971e4e812906c669080a7533f71
File type: ELF 64-bit LSB pie executable, ARM aarch64,
           interpreter /system/bin/linker64, stripped.
Contains obfs4 / snowflake / webtunnel / meek transport code.

Install steps (exact)
---------------------
1. Finish the fail-closed test first: 0.5.5 WITHOUT this file,
   bridges ON, confirm Tor refuses to start with a clear message,
   then bridges OFF and confirm normal connect.
2. Copy this file into your phone project at exactly:
   app/src/main/jniLibs/arm64-v8a/libLyrebird.so
   sitting next to libtor.so in the same folder.
   Filename case is exact: libLyrebird.so (capital L).
3. Rebuild and reinstall 0.5.5 (Run in Code On The Go).
4. Test bridges: drawer -> BRIDGES -> obfs4 (paste fresh bridge
   lines from bridges.torproject.org or @GetBridgesBot on Telegram),
   then Snowflake (no lines needed). Status should show
   "via obfs4 bridge" / "via Snowflake bridge".

Get it yourself instead (manual alternative)
--------------------------------------------
1. Go to torproject.org -> Download Tor Browser -> Android,
   or directly: https://dist.torproject.org/torbrowser/
   and pick the newest stable version folder (not an alpha like 17.0a1).
2. Download tor-browser-android-aarch64-<version>.apk
   (aarch64 = arm64; do NOT use armv7 or x86_64).
3. An APK is a zip: rename it to .zip or open it with a zip app.
4. Extract lib/arm64-v8a/libLyrebird.so
5. Put it in app/src/main/jniLibs/arm64-v8a/ next to libtor.so,
   rebuild, reinstall, test as above.

Note: Orbot does NOT contain a usable copy of this file.
