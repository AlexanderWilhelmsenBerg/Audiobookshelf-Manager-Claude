import com.android.build.api.artifact.SingleArtifact

plugins {
    id("shelfplayer.android.application.compose")
    id("shelfplayer.hilt")
    alias(libs.plugins.ksp)
    // PRODUCT_SPEC 17.3 — this module contributes debug coverage data to the root `gate` variant; the thresholds live in the root build.
    alias(libs.plugins.kover)
}

val companion = providers.gradleProperty("bookwave.companion").map(String::toBooleanStrict).orElse(false).get()
val githubRelease = providers.gradleProperty("bookwave.githubRelease").map(String::toBooleanStrict).orElse(companion)
val tvPrototype = providers.gradleProperty("bookwave.tvPrototype").map(String::toBooleanStrict).orElse(true)
val tvPairingHost = providers.gradleProperty("bookwave.tvPairingHost").orElse("alexanderwilhelmsenberg.github.io")

android {
    defaultConfig {
        if (companion) applicationId = "org.homebord.bookwave.companion"
        val installId = requireNotNull(applicationId)
        resValue("string", "system_action_package", installId)
        buildConfigField("boolean", "BOOKWAVE_COMPANION", companion.toString())
        buildConfigField("String", "BOOKWAVE_TV_PAIRING_HOST", "\"${tvPairingHost.get()}\"")
        resValue(
            "string",
            "asset_statements",
            """[{\"include\":\"https://${tvPairingHost.get()}/.well-known/assetlinks.json\"}]""",
        )
        manifestPlaceholders["bookwavePhoneTvPairing"] = !companion
        manifestPlaceholders["bookwaveTvPairingHost"] = tvPairingHost.get()
        manifestPlaceholders["bookwaveTvPairingPath"] = "/pair-tv"
        manifestPlaceholders["bookwaveInstallLabel"] =
            if (companion) "@string/companion_app_name" else "@string/app_name"
        manifestPlaceholders["bookwaveInstallIcon"] =
            if (companion) "@drawable/ic_bookwave_companion" else "@mipmap/ic_launcher"
        manifestPlaceholders["bookwaveRoundIcon"] =
            if (companion) "@drawable/ic_bookwave_companion" else "@mipmap/ic_launcher_round"
        manifestPlaceholders["bookwaveDefaultShortcutIcon"] =
            if (companion) "@drawable/ic_bookwave_companion" else "@mipmap/ic_launcher_bookwave"
        manifestPlaceholders["bookwaveDefaultShortcutRoundIcon"] =
            if (companion) "@drawable/ic_bookwave_companion" else "@mipmap/ic_launcher_bookwave_round"
    }
    buildTypes.named("debug") {
        resValue("string", "system_action_package", "${android.defaultConfig.applicationId}.debug")
        manifestPlaceholders["bookwaveTvPrototype"] = !companion && tvPrototype.get()
        manifestPlaceholders["bookwaveTvPairingPath"] = "/pair-tv/debug"
    }

    namespace = "com.example.shelfplayer"

    // Only GitHub-distributed APKs include the installer.
    sourceSets {
        if (companion) {
            named("main") {
                java.srcDir("src/companion/kotlin")
                res.srcDir("src/companion/res")
            }
        }
        named("debug") {
            java.srcDir("src/githubUpdates/kotlin")
            res.srcDir("src/githubUpdates/res")
        }
        named("release") {
            if (githubRelease.get()) {
                java.srcDir("src/githubUpdates/kotlin")
                res.srcDir("src/githubUpdates/res")
                manifest.srcFile("src/githubUpdates/AndroidManifest.xml")
            } else {
                java.srcDir("src/storeDistribution/kotlin")
            }
        }
        named("benchmark") { java.srcDir("src/storeDistribution/kotlin") }
    }

    buildFeatures {
        buildConfig = true
    }

    /*
     * PRODUCT_SPEC SET-002 / ADR-0022 — the language setting is why this is off.
     *
     * An app bundle splits resources by language by default and Play installs only the device's own. An
     * in-app language picker then offers a language whose strings are not on the device, and every label
     * silently falls back to English — which is exactly the failure the setting exists to fix. The
     * alternative is Play Core's on-demand language download; disabling the split costs a few hundred
     * kilobytes and no runtime dependency.
     */
    bundle {
        language {
            enableSplit = false
        }
    }
}

/*
 * PRODUCT_SPEC 9.2 / ADR-0002 — Phase 0 hosts the `feature:*` code as packages inside `:app`.
 *
 * The package boundaries from PRODUCT_SPEC 16.4 are respected (`feature.home`, `feature.library`,
 * `feature.book`), so promoting each of them to its own Gradle module later is a move, not a
 * rewrite. The core, data, domain and playback boundaries are already real modules, because those
 * are the ones the dependency rules in PRODUCT_SPEC 9.3 actually constrain.
 */
dependencies {
    implementation(libs.androidx.glance.appwidget)
    implementation(projects.core.common)
    implementation(projects.core.database)
    implementation(projects.core.datastore)
    implementation(projects.core.designsystem)
    implementation(projects.core.model)
    implementation(projects.core.network)
    implementation(projects.data.auth)
    implementation(projects.data.downloads)
    implementation(projects.data.library)
    implementation(projects.data.settings)
    implementation(projects.domain)
    // PRODUCT_SPEC PLAY-001 — the media service and the controller the screens drive it through.
    implementation(projects.playback)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.window.size)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    // PRODUCT_SPEC SYNC-003 — persistent background refresh. `hilt-work` is what lets a Worker be
    // constructed with injected dependencies rather than reaching into the graph through a static.
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.coil.compose)
    implementation(libs.google.code.scanner)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.haze)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zxing.core)
    // Garmin Connect IQ Mobile SDK; exact version pinned in the catalog. Garmin Connect Mobile is
    // still the wireless transport service at runtime and its absence is exposed by GarminBridge.
    implementation(libs.garmin.connectiq)

    testImplementation(projects.core.testing)
    testImplementation(libs.turbine)
    // PRODUCT_SPEC 17.1 — the UI tier, on the JVM.
    //
    // `ui-test-junit4` with Robolectric rather than an `androidTest` source set, so these run inside
    // `verifyDebug` on every build and on every pull request. An instrumented tier needs an emulator,
    // which this project's CI does not have, and a test suite nothing runs is not a regression net.
    //
    // What it can assert is the semantics tree — content descriptions, roles, toggleable state, merged
    // nodes — which is exactly what a screen reader consumes. What it cannot assert is what a real
    // device does with it: that is PRODUCT_SPEC 17.2's matrix, and it needs hardware.
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.okhttp)
    if (githubRelease.get()) add("releaseImplementation", libs.okhttp)
}

/*
 * Release- and benchmark-only sources are compiled on every pull request, on purpose.
 *
 * `verifyDebug` no longer runs release unit tests or Kover's release/benchmark artefacts, which used to pull
 * these compiles in as a side effect. What is kept is the compile evidence: `app/src/release`,
 * `app/src/benchmark` and `playback/src/release` (a Hilt module), plus the library release variants they
 * consume. `main.yml` assembles release but never builds the benchmark variant (docs/risks.md R-25), so
 * without this edge the benchmark source set would rot unseen. The Kotlin compile tasks are used rather
 * than `hiltJavaCompile<Variant>`: they are known to exist from CI logs, and `hiltJavaCompileBenchmark`
 * has never run here. Adding it (and detekt for these variants) is a follow-up once it is confirmed with
 * `./gradlew :app:tasks --all`.
 */
tasks.named("verifyDebug") {
    dependsOn("compileReleaseKotlin", "compileBenchmarkKotlin")
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val mapping = variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE)
    val garminParcelables = setOf("IQApp", "IQDevice", "IQMessage").map { "com.garmin.android.connectiq.$it" }
    val verify = tasks.register("verifyGarminReleaseParcelables") {
        group = "verification"
        description = "Verify that R8 preserved the class names used by Garmin Connect broadcasts."
        inputs.file(mapping)
        doLast {
            val missing = mapping.get().asFile.useLines { lines ->
                val declarations = lines.filter { it.startsWith("com.garmin.android.connectiq.") }.toSet()
                garminParcelables.filter { "$it -> $it:" !in declarations }
            }
            check(missing.isEmpty()) { "R8 changed Garmin Connect parcelable names: ${missing.joinToString()}" }
        }
    }
    tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn(verify) }
}

/*
 * PRODUCT_SPEC 17.1 — the rendered UI tier runs on the debug variant, and only there.
 *
 * `ui-test-manifest` is what declares the `ComponentActivity` that `createComposeRule` launches, and it
 * is a `debugImplementation` on purpose: shipping a test activity in a release build would be a strange
 * thing to do to fix a test. The release unit-test variant therefore has no activity to launch, and
 * these classes are excluded from it rather than being made to pass by weakening the release build.
 *
 * Nothing is lost. The debug variant is what `verifyDebug` gates on and what CI runs, and the code under
 * test is identical in both — a Compose semantics tree does not change with the build type. The release
 * unit tests themselves run in `main.yml` (`testReleaseUnitTest`), not in `verifyDebug`, so this exclusion
 * only takes effect there.
 *
 * **The `ScreenTest` suffix is a contract, not a description.** Any test class that calls
 * `createComposeRule` has to carry it, whether or not the thing it renders is a screen; one that does not
 * fails only in the release variant, with an unresolvable launcher intent rather than an assertion.
 * (Do not write the exclusion's glob inside a KDoc block — its `*` followed by `/` closes the comment.)
 */
tasks.withType<Test>().configureEach {
    if (name == "testReleaseUnitTest") {
        exclude("**/*ScreenTest.class")
    }
}

/*
 * PRODUCT_SPEC 17.3 — the root coverage gate measures the debug variant only (docs/architecture/build.md).
 *
 * Kover's built-in total variant merges every build variant, which dragged `testReleaseUnitTest` and the
 * release and benchmark Kover artefacts into every pull request. The custom `gate` variant is what the
 * root `koverVerifyGate` aggregates.
 */
kover {
    currentProject {
        createVariant("gate") {
            add("debug")
        }
    }
}
