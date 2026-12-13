#!/bin/sh
# Build mudif-settings .deb from source (Debian guest or rig).
# Needs: cmake, qt6-base-dev, libx11-dev, dpkg-dev.
set -e
ARCH="${1:-arm64}"
cmake -B build -DCMAKE_BUILD_TYPE=Release
cmake --build build -j"$(nproc)"
ROOT="pkg-$ARCH"
rm -rf "$ROOT"
DESTDIR="$PWD/$ROOT" cmake --install build
mkdir -p "$ROOT/DEBIAN"
cat > "$ROOT/DEBIAN/control" <<CONTROL
Package: mudif-settings
Version: 1.0-1mudif2
Architecture: $ARCH
Maintainer: taqniamostakbal
Depends: libqt6widgets6, libqt6gui6, libqt6core6
Description: Mudif system settings (Arabic)
CONTROL
dpkg-deb --build "$ROOT" "mudif-settings_1.0-1mudif2_$ARCH.deb"
