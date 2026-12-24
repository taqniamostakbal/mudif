plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.bolm.mudif"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.bolm.mudif"
        minSdk = 28
        targetSdk = 34
        versionCode = 12
        versionName = "0.3.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        getByName("debug") {
            // Pinned debug keystore: the SAME key across builds so updates
            // install in-place instead of failing with "signature does not
            // match". Fingerprint recorded in
            // app/debug.keystore.fingerprint.txt.
            // The keystore file and its passwords are NEVER committed:
            // CI restores app/debug.keystore from the
            // DEBUG_KEYSTORE_BASE64 repository secret and passes the
            // passwords as environment variables
            // (DEBUG_KEYSTORE_PASSWORD, DEBUG_KEY_PASSWORD); local builds
            // use -PdebugKeystorePassword=... -PdebugKeyPassword=... (or
            // the same env vars). Without the file, Gradle falls back to
            // its auto-generated debug keystore.
            val ksFile = file(System.getenv("DEBUG_KEYSTORE_FILE") ?: "debug.keystore")
            if (ksFile.exists()) {
                storeFile = ksFile
                val sp = System.getenv("DEBUG_KEYSTORE_PASSWORD")
                    ?: project.findProperty("debugKeystorePassword") as String?
                if (sp != null) storePassword = sp
                keyAlias = "androiddebugkey"
                val kp = System.getenv("DEBUG_KEY_PASSWORD")
                    ?: project.findProperty("debugKeyPassword") as String?
                if (kp != null) keyPassword = kp
            }
        }

        create("release") {
            // Release signing for Uptodown/direct distribution. Keystore and
            // passwords are NEVER committed: CI/local provide them via env
            // (RELEASE_KEYSTORE_FILE, RELEASE_KEYSTORE_PASSWORD,
            // RELEASE_KEY_ALIAS, RELEASE_KEY_PASSWORD) or -P properties.
            val ksFile = file(System.getenv("RELEASE_KEYSTORE_FILE") ?: "release.keystore")
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                    ?: project.findProperty("releaseKeystorePassword") as String?
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                    ?: project.findProperty("releaseKeyAlias") as String? ?: "mudif"
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
                    ?: project.findProperty("releaseKeyPassword") as String?
            }
        }
    }



    flavorDimensions += "distribution"
    productFlavors {
        create("full") {
            dimension = "distribution"
            // Google Cast (proprietary Play Services) included.
        }
        create("fdroid") {
            dimension = "distribution"
            // F-Droid build: no proprietary Cast SDK; CastManager stub.
        }
    }

    buildTypes {
        debug {
            // Pinned debug keystore (app/debug.keystore): every CI build signs
            // with the SAME key so updates install in-place instead of
            // failing with "signature does not match". Fingerprint recorded in
            // app/debug.keystore.fingerprint.txt.
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
    }
    packaging {
        jniLibs {
            // Legacy packaging keeps .so files extractable:
            // required for the bootstrap symlink trick (see doc/ARCHITECTURE.md)
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.material)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.snakeyaml)
    implementation(libs.commons.compress)
    // Zstd/TAR.ZST runtime for Commons Compress (BSD-2 bindings,
    // BSD-3 native Zstd); arm64-v8a + x86_64 natives.
    implementation(libs.zstd.jni)
    // P6: XZ support for commons-compress (Debian .tar.xz extraction).
    // XZCompressorInputStream needs the XZ for Java runtime library.
    implementation("org.tukaani:xz:1.9")
    // P17.5: Termux:X11 from OUR fork (taqniamostakbal/termux-x11),
    // commit 7b3151d3525127216b78ad2b363b426e56f51312, which carries the
    // Mudif viewer edits (touch mode applied at startup, Mudif purple
    // keys). P17.3 proved the tiny-computer JitPack artifact silently
    // ignores edits to the vendored termux-x11/ copy; P17.4 proved the
    // vendored copy cannot be built as a local module (it lacks the
    // generated Prefs class and the hidden-API stubs). The fork is the
    // complete upstream repo with the 4 Mudif edits, so JitPack builds
    // it the same way it built the original. Keep the kotlin-stdlib
    // excludes: the module's transitive deps can pull kotlin-stdlib
    // 2.1.20, which conflicts with the project's Kotlin 2.0.20.
    // P18.1: fork commit fc815a5 adds the floating keyboard button
    // (FAB) that shows/hides the extra keys on demand.
    // P18.2: fork commit 38a73e4 fixes the drag: a plain single-finger
    // drag now moves the cursor in SimulatedTouch (the tactile-mouse
    // mode), and the FAB bottom margin is 91dp so it clears the 75dp
    // keys bar when shown.
    // P18.3: fork commit 22d647b restyles the keys bar as a light card
    // (white rounded keys, dark text, purple pressed, held key stays
    // purple), shrinks it to 56dp (28dp/row), and sets the FAB margin
    // to 72dp. The app-side settings screen + landscape lock are in
    // this PR (ViewerPrefs / SettingsActivity / X11Session).
    // P18.3.1: fork commit 63aca3c tints the 5 icon keys (arrows +
    // keyboard) dark on the light card, white when pressed/held — the
    // P18.3 restyle left the white icon drawables untinted, so the
    // icons were invisible on the white keys (rig FAIL item 3).
    // P18.5: fork commit b1c96fb adds the raw drag path in
    // SIMULATED_TOUCH (cursor follows the finger, bypassing
    // GestureDetector onScroll slop/batching).
    // p30: fork commit 89638a7 makes BACK exit the viewer to the
    // Mudif app (finish) instead of forwarding BACK to the X
    // desktop (the p29 rig FAIL: BACK never left the viewer, because
    // the foreground activity is the fork's MainActivity, not
    // VncActivity). The fix is in the fork's MainActivity
    // (OnBackInvokedCallback + dispatchKeyEvent + onBackPressed).
    // p58: fork commit 1f1fc6af compacts the mouse bar to a fixed
    // 164x102dp, gear opens the viewer settings, raw Trackpad drag
    // (cursor moves on the first pixel, no 8dp slop dead zone).
    // p62: fork commit 0a8f91be turns the bar into a single-row pill
    // (three 48dp zones with L/M/R mouse icons + 40dp gear, 208x56dp,
    // 45 percent shorter, 30 percent less area) and drops the 100ms
    // gear tap gate, so a normal deliberate tap opens the settings.
    // p67: fork commit 39161487 makes KeyInterceptor.launch() passive
    // (no WRITE_SECURE_SETTINGS write, no ADB dialog); the
    // accessibility service is manual now, enabled by hand in Android
    // Settings > Accessibility, and the switch opens that screen.
    // p77: fork commit 7a96cffa1 removes both mouse bars (only the X
    // arrow cursor stays) and replaces the "Not connected" stub
    // with Mudif's own screen (penguin, Arabic, start-desktop retry).
    implementation("com.github.taqniamostakbal:termux-x11:1e98c2b3e18acd113e6d5d17acf1c653d059c836") {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
    // NetHunter PTY terminal (Tiny Container's Global.terminalSession).
    // P5.8: the persistent PTY session that owns the container and takes
    // the GUI commands. Same JitPack repo, same tiny-computer org.
    // P5.8-fix: terminal-lib's pom pulls kotlin-stdlib 2.1.20, which
    // conflicts with the project's Kotlin 2.0.20 (same conflict that
    // forced the excludes on termux-x11 above). Exclude it: the lib's
    // classes are pure Java and never reference Kotlin at runtime
    // (verified against the real AAR classes.jar).
    implementation(libs.terminal.lib) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
    // Phase 2 — Google Cast sender (live HLS, Default Media Receiver)
    // + route chooser dialog. No Remote Display API (deprecated 2021).
    "fullImplementation"(libs.play.services.cast.framework)
    implementation(libs.androidx.mediarouter)
    // p48: Lottie for the bottom-nav animated icons (Anas ordered a
    // library). The 5 tab animations are LottieFiles JSON in res/raw/,
    // one LottieAnimationView per tab in ui.nav.BottomNavView.
    implementation(libs.lottie)
    // F8 half B: ZXing core for the remote-control QR code (address
    // only, never the password). Jar from the local Maven repo.
    implementation(libs.zxing.core)
    // p118: JUnit 4 for the one KeyboardLayout unit test.
    testImplementation(libs.junit)
}
