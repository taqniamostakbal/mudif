# PC store adapters, probes, per-game profile (p242)

Clean-room only. No DroidDeck (GPL-3.0) code/assets, no Steam depot
extraction, no accounts or passwords handled, no fake library sync,
no localhost.

## Research verdicts (checked 2026-12-20)

| Route | Licence | ARM64 | Official library route | Mudif decision |
|---|---|---|---|---|
| Steam client | Proprietary (Valve) | ARM64 build exists for Valve's own ARM hardware; Valve states Steam for Linux is not supported on ARM hardware generally | Web API `IPlayerService/GetOwnedGames` with the user's own key + visible profile | Detect a user-installed client, parse local `appmanifest_*.acf`; parse a GetOwnedGames response the user fetched with their own key. Key is never collected or stored |
| Proton | Mixed per-component | Upstream source builds ARM64EC (`proton_11.0`, FEX included, `--target-arch=arm64`, ARM64 SDK containers); no redistributable ARM64 artifact for arbitrary devices | n/a | Stays `SOURCE_BUILD_REQUIRED`; Wine ARM64EC is the shipped route |
| Legendary (Epic) | GPL-3.0-or-later | Python, runs on ARM64 | None: Epic publishes no third-party store-library OAuth/API; Legendary uses the launcher protocol | Not bundled. Detect user-installed binary, read its local `installed.json` only; login stays user + tool in terminal |
| heroic-gogdl (GOG) | GPL-3.0 | Python, runs on ARM64 | None: GOG publishes no third-party store-library API | Not bundled. Detect binary only; lawful files import as-is |
| Heroic | GPL-3.0 | Electron; ARM64 builds exist upstream | None (wraps Legendary/gogdl/Nile) | Not bundled. Detect binary only |
| gamescope | BSD-2-Clause | Builds on ARM64; Debian contrib package | n/a | Use only when a real ARM64 binary is probed in the guest (`--backend sdl` nested in X11 guest, FSR when profile allows). Unproven on device |
| MangoHud | MIT | Builds on ARM64 | n/a | `hud=mangohud` in per-game profile, only when binary probed; else `MUDIF_HUD_UNAVAILABLE` |
| Fossilize | MIT | Builds on ARM64 | n/a | Capture env only when the real Vulkan layer json is probed in the guest |
| esync/fsync/ntsync | Proton backends / kernel | ntsync: kernel 6.14+ `/dev/ntsync`; fsync: `futex_waitv` kernel 5.16+; esync: eventfd | n/a | Upstream Wine 11 dropped esync/fsync. Env emitted only when the installed wineserver binary carries the backend marker AND the kernel feature is probed. The old unconditional `WINEESYNC=1` was a no-op claim on vanilla Wine and is removed |

## What shipped in code

- `engine/PcStoreAdapters.kt`: guest binary probe (AArch64 ELF or
  shebang script only; x86-64 ELF in guest = absent), Fossilize layer
  probe, `/dev/ntsync` + kernel version probe, wineserver sync-backend
  marker scan, sync decision (ntsync > fsync > esync > wineserver),
  per-game profile file, store adapter metadata, Steam manifest /
  Legendary registry / GetOwnedGames parsers, byte-capped log tail,
  clean-room minimal JSON parser.
- Per-game profile: `.mudif-profile.txt` in the game folder
  (`hud`, `sync`, `gamescope`, `fossilize`, `wine_debug`, validated
  `env.*` overrides; `LD_PRELOAD`/`PATH`/`WINEPREFIX` etc. dropped).
- `PcGameLibrary.launchCommand`: probe + profile wired in; HUD env,
  Fossilize env, sync env, gamescope runner by probed path, per-game
  log rotation at 5 MB (`.old` kept).
- `PcGamesActivity`: real probe at launch (fixes the dead
  `installed["gamescope"]` path: no component ever populated it),
  profile loaded per game, log viewer uses the capped tail.
- `ComponentManager` manifest: gamescope/MangoHud/Fossilize honest
  `SOURCE_BUILD_REQUIRED` entries (guest package or user build).
- Tests: `PcStoreAdaptersTest` (9 tests) + existing suites, 53 tests
  green on JVM compile of the engine subset.

## Honest limits

- No store login, download, or library sync is performed by Mudif.
  Epic/GOG have no official third-party route; Steam owned-games
  needs the user's own API key used by the user.
- gamescope/MangoHud/Fossilize are probe-gated and unproven on the
  owner's phone until a device test with the binaries installed in
  the guest.
- Proton ARM64 remains source-build-required; nothing here ships or
  extracts a Valve artifact.
- Android UI compile (PcGamesActivity) was not built in this tranche;
  engine + tests were compiled and run on JVM.
