# Stock Debian .deb assets (F-Droid route)
Unmodified Debian 13 packages bundled in assets/mudif-debs.
F-Droid route: fetch from Debian mirror at install/build time and verify
against stock-debs.sha256 (arm64 + all listed; amd64 mirrors arm64 set),
instead of shipping prebuilt binaries inside the APK.
Custom packages (pcmanfm-qt mudif1, mudif-settings mudif1) are NOT stock:
see native/pcmanfm-qt and native/mudif-settings.
