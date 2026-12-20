# Engine components: CI build and manifest pinning

The PC-game engine needs FEX, Box64, Wine (ARM64EC) and Mesa
Turnip/PanVK. None of them publishes an official redistributable
ARM64 artifact Mudif can pin, so Mudif builds them itself from the
pinned upstream sources in
`.github/workflows/build-engine-components.yml` (manual dispatch,
native `ubuntu-24.04-arm` runner, ccache per component).

Components install inside the Debian guest at
`/opt/mudif-engine/<id>/<version>`; every artifact is a
deterministic tar.gz of exactly that tree plus the upstream
`LICENSE` and a `SOURCE.txt` (repo, tag, commit, licence, toolchain
hash). Prefixes are baked to the install path, so no relocation is
needed or claimed.

## Pinned upstream (verified 2026-12-20)

| Component | Tag | Commit | Licence |
|---|---|---|---|
| FEX | FEX-2612.1 | 89de358992ff7d14a789010f320d067866d9697d | MIT |
| Box64 | v0.4.4 | 2f130fab1d6e1a4ee8a71dc60cfdfcc839ad192a | MIT |
| Wine | wine-11.0 | db11d0fe6a169c457e23d007e20404643d067aa8 | LGPL-2.1-or-later |
| Mesa | mesa-26.3.2 | 959338a325b2ef29977b68cd67fd34df39a97093 | MIT (Mesa) |

PE toolchain: llvm-mingw 20261215,
`llvm-mingw-20261215-ucrt-ubuntu-22.04-aarch64.tar.xz`
(78,065,192 bytes, size pinned in the workflow; the job records
the actual SHA-256 in each artifact's `SOURCE.txt` because it was
not independently verified when the workflow was written).

Build shapes, from upstream docs:

- FEX: Linux ARM64 (`TUNE_CPU=none`, clang/lld, LTO, thunks off)
  plus the ARM64EC emulation DLL (`libarm64ecfex.dll`, installed to
  `lib/wine/aarch64-windows`) and, best effort, the WOW64 x86
  module (`lib/wine/i386-windows`).
- Box64: generic ARM64 + dynarec + `BAD_SIGNAL=ON` (Android-kernel
  signal workaround from upstream COMPILE.md) + Box32, plus best
  effort `wowbox64.dll` for Wine WOW64.
- Wine: `--enable-archs=arm64ec,aarch64,i386 --with-mingw=clang
  --with-x --with-vulkan --disable-tests` on the ARM64 runner.
- Mesa: native glibc build for the Debian guest (not Android NDK):
  `vulkan-drivers=freedreno,panfrost`, `freedreno-kmds=kgsl,msm`,
  panfrost precomp compiler. Packaged as two ICD artifacts
  (`turnip`, `panvk`), each with
  `share/vulkan/icd.d/<driver>_icd.json` whose `library_path` is
  the absolute guest path. PanVK on Mali-G57 is experimental;
  vendor Vulkan stays the A07 default.

Proton stays `SOURCE_BUILD_REQUIRED`: no official ARM64 artifact,
and extracting a Steam depot is not a redistribution route.

## Stage 2 status (run 50643523915, 2026-12-20)

FEX, Box64 and Wine built and published; Mesa failed in its build
step after 53 s, so Turnip/PanVK remain `SOURCE_BUILD_REQUIRED`.
Pinned in the manifest from the published assets:

| Asset | Bytes | SHA-256 |
|---|---:|---|
| box64-0.4.4.tar.gz | 9,098,412 | f538b6e3f8bd22b643e8fbc9bf4033a804e06ac54595d18a7f9c51fdce4d4357 |
| fex-2612.1.tar.gz | 5,752,962 | faf9b12c4cc27ffb686f78387ffa0c0a4f82a4e48a521309470137733e752965 |
| wine-11.0.tar.gz | 473,952,020 | b26d503c9e032f9f6fa481b98a2947b7386f53d19bc1f7ff6f1b8039e7772bb8 |

FEX/Box64 were downloaded and re-hashed locally; their tar
contents set `requiredFiles`. Wine was not downloaded again
(474 MB); `bin/wine` + `LICENSE` + `SOURCE.txt` come from the
workflow packaging step, and the UI warns about the download and
extraction space. Future Wine packages prune headers/man pages,
static/import libraries and strip PE DLLs; that changes the next
asset hash, never the pinned one above.

Mesa then succeeded in run 50646378056 after the workflow gained
Meson >= 1.5, the versioned LLVM 18 toolchain, and the missing X11
development packages. Turnip and PanVK were downloaded, re-hashed,
and inspected locally on 2026-12-20; both are now `DOWNLOADABLE`:

| Asset | Bytes | SHA-256 |
|---|---:|---|
| turnip-26.3.2.tar.gz | 3,337,399 | aac2af19324e07a47ba02f4cfc787b40d075ac20420f298e8566632c1ead521e |
| panvk-26.3.2.tar.gz | 5,052,277 | be36e7ca399aea1d3f0d27b24c1d80ee35a8aa95e8a6de708f19775e013ea643 |

Each tar contains only `LICENSE`, `SOURCE.txt`, the aarch64 Vulkan
library, and its ICD JSON. The JSON `library_path` values are the
absolute guest paths under `/opt/mudif-engine/turnip/26.3.2` and
`/opt/mudif-engine/panvk/26.3.2`, matching `LightEngine`'s
`VK_ICD_FILENAMES` layout. Phone initialisation is not proven.

## Stage 2 procedure (for the next green component)

1. Run the workflow with `component=all`, `publish=true`. Assets
   land on the `mudif-engine-components` prerelease:
   `fex-2612.1.tar.gz`, `box64-0.4.4.tar.gz`, `wine-11.0.tar.gz`,
   `turnip-26.3.2.tar.gz`, `panvk-26.3.2.tar.gz`, each with a
   `.sha256` sidecar.
2. Download each asset, verify `sha256sum` against the sidecar,
   record exact byte sizes. Never copy a hash from a web page
   without hashing the downloaded file.
3. In `EngineComponents.manifest`, flip fex/box64/wine/turnip/panvk
   to `DOWNLOADABLE` with:
   - `downloadUrl` =
     `https://github.com/taqniamostakbal/mudif/releases/download/mudif-engine-components/<asset>`
     (github.com is already in the ComponentManager allow-list),
   - `sha256`, `sizeBytes` from step 2,
   - `archiveKind = TAR_GZ`,
   - `requiredFiles`: fex `bin/FEX`,
     `lib/wine/aarch64-windows/libarm64ecfex.dll`; box64
     `bin/box64`; wine `bin/wine`; turnip
     `lib/libvulkan_freedreno.so`,
     `share/vulkan/icd.d/freedreno_icd.json`; panvk
     `lib/libvulkan_panfrost.so`,
     `share/vulkan/icd.d/panfrost_icd.json`
     (confirm exact names from the artifact listing first).
4. Update the Arabic notes, run the unit tests, ship as its own
   tranche, then phone-test: install each component from the
   Games tab, check state/rollback/remove, and only then try a
   lawful free Windows game for 30 s with FPS/RAM measured on the
   phone itself. CI/rig success is not phone proof.

## Known unknowns (first CI run decides)

- Whether upstream Wine 11.0 ARM64EC builds clean with
  llvm-mingw 20261215 and which features configure drops.
- FEX WOW64 i386 module flags (best-effort step; absence is
  recorded in `SOURCE.txt`, not hidden).
- Mesa meson option names at 26.3.2 beyond the documented ones
  (`vulkan-drivers`, `freedreno-kmds`, `tools=panfrost`,
  `install-precomp-compiler` are from upstream docs; the
  disable-list is standard but unverified at this tag).
- Whether Turnip/kgsl and PanVK actually initialise on Nova 9 /
  A07 inside proot. Only the phones can prove that.
