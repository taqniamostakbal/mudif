# F-Droid provenance — native/binary pieces (audit 2026-12-13)
Source audit ZIP sha256 ce14b5b86268511be31f8a8c8a9c4eea8c33ea2fe27f8c17203f4b04ebe0e385.

| Piece | Origin | License | F-Droid route |
|---|---|---|---|
| libfakelink.so | own source native/fakelink/fakelink_nolibc.c, rebuild verified | MIT | build in recipe |
| libXlorie.so x86_64 | CI from termux/termux-x11 @ b1c8877 | Apache-2.0 | build in recipe (NDK version unrecorded) |
| libXlorie.so arm64 | inside JitPack AAR of own fork @ 1e98c2b | Apache-2.0 | build fork in recipe, drop JitPack |
| termux-x11 library | JitPack com.github.taqniamostakbal:termux-x11:1e98c2b (own fork) | Apache-2.0 | submodule/build in recipe |
| terminal-lib | JitPack com.github.tiny-computer:terminal-lib:e7a15b7 | check upstream | build in recipe |
| libtiny_proot.so + libtiny_loader.so | Termux package proot 5.1.107.102 binary, renamed (NOT built here; proot-shm-helper is upstream termux/proot SysV IPC, Mudif removed --sysvipc because it froze the session) | GPL-2.0 | build termux/proot from source |
| libandroid-shmem.so, libtalloc.so.2 | Termux package binaries | BSD-3 / LGPL-3.0+ | build from source (vendored lorie/shm exists) |
| pcmanfm-qt, mudif-settings (mudif1 .deb) | binary only, no source/patch found | LGPL-2.1+ / MIT | recover or rewrite (mudif-settings is small) |
| mudif-debs stock .deb | unmodified Debian 13 packages | per-package | fetch from Debian mirror at build/runtime with checksums |
| Google Cast framework | proprietary play-services-cast | proprietary | F-Droid flavor without Cast |
