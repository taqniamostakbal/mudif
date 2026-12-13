#!/bin/sh
# Build libfakelink.so (nolibc v2) for both ABIs. Verified 2026-12-13:
# x86_64 build exports link() with zero NEEDED libraries.
set -e
cd "$(dirname "$0")"
OUT=../../app/src/main/assets/fakelink
aarch64-linux-gnu-gcc -shared -fPIC -nostdlib -o "$OUT/arm64/libfakelink.so" fakelink_nolibc.c
x86_64-linux-gnu-gcc  -shared -fPIC -nostdlib -o "$OUT/x86_64/libfakelink.so" fakelink_nolibc.c
