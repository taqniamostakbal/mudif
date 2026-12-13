# proot build (F-Droid route)
Source: https://github.com/termux/proot tag v5.1.107.102 (same version as the
previously shipped Termux package binary). License GPL-2.0 (COPYING upstream).

Verified 2026-12-13 (x86_64 host proof):
  git clone https://github.com/termux/proot && git checkout v5.1.107.102
  cd src && make loader/loader
  -> ELF 64-bit x86-64, statically linked (matches shipped libtiny_loader.so profile)

Full Android build (arm64 + x86_64, in F-Droid recipe with NDK):
  - build talloc from source (LGPL-3.0-or-later) and libandroid-shmem from
    vendored termux-x11/src/main/cpp/lorie/shm (BSD-3-Clause)
  - make -C src PROOT_WITH_LIBANDROID_SHMEM=1 \
      PROOT_UNBUNDLE_LOADER=<libexec path> CROSS_COMPILE=<ndk triple>-
  - ship proot as libtiny_proot.so, loader as libtiny_loader.so
  - do NOT pass --sysvipc at runtime (shm-helper freezes on missing Termux tmp)
