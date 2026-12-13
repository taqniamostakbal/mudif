# Removing JitPack for F-Droid (2026-12-13)
Verified on GitHub: taqniamostakbal/termux-x11 (own fork, GPL-3.0) and
tiny-computer/terminal-lib (GPL-3.0) both exist as source repos.

Current deps (app/build.gradle.kts):
- com.github.taqniamostakbal:termux-x11:1e98c2b3e18acd113e6d5d17acf1c653d059c836
- com.github.tiny-computer:terminal-lib:e7a15b7877 (check exact line in gradle)

F-Droid route (recipe, no app-code change):
1. srclibs: termux-x11 @ 1e98c2b, terminal-lib @ e7a15b7 (pinned commits).
2. prebuild: build both as Android library modules (their own gradle),
   publish to local maven dir inside the build, or include as subprojects
   via settings patch in the recipe.
3. sed the two JitPack coordinates to the locally built artifacts and
   remove the jitpack.io repository from settings.gradle.kts.
Known risk (P17.4): vendored termux-x11/ copy lacks generated Prefs +
hidden-API stubs; the fork repo is the complete upstream tree, so build
from the fork, not the vendored copy.

Verified 2026-12-13 by cloning the fork at 1e98c2b: it is a complete
Gradle project (settings.gradle includes :app, :shell-loader,
:shell-loader:stub; app/build.gradle applies maven-publish with
groupId com.github.termux-x11, artifactId termux-x11; jitpack.yml only
pins openjdk17). So the F-Droid recipe builds it exactly as JitPack did:
  ./gradlew :app:publishToMavenLocal (JDK 17, NDK for lorie native build)
then Mudif resolves com.github.termux-x11:termux-x11 from mavenLocal
instead of jitpack.io. Same pattern for terminal-lib.
Remaining proof: full Gradle build needs Android SDK/NDK (absent in this
environment); recipe carries ndk pin once CI/F-Droid build confirms.
