package dev.flak.ai.domain

import dev.flak.ai.BuildConfig

/**
 * Whether the job-lifecycle diagnostics log, Network Inspector and the dev screen's own toggles for
 * them may be used at all. DEVICE FAIL: these were gated on `BuildConfig.DEBUG` alone, which a real
 * device-test build never has — a test build is deliberately built as the `release` Gradle build
 * type (to exercise real release-shaped behavior: R8, signing, no debuggable flag) but is still not
 * the final release-key-signed STABLE store release, and is exactly the build STOP/viewport/job-lifecycle
 * issues need to be debugged on. Only a genuine STABLE build hides diagnostics; every DEV/BETA/RC
 * build — whichever Gradle build type it was compiled as — keeps them.
 */
val diagnosticsAllowed: Boolean
    get() = BuildConfig.DEBUG || BuildConfig.RELEASE_STATUS != "STABLE"
