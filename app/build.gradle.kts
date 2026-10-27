import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
    id("io.github.takahirom.roborazzi")
}
// ---- Versioning: one source of truth (version.properties) for name, code, status and label ----
val versionProps = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
val appName: String = versionProps.getProperty("APP_NAME")
val baseVersion: String = versionProps.getProperty("VERSION")
val releaseStatus: String = versionProps.getProperty("RELEASE_STATUS").uppercase().also { require(it in setOf("DEV", "BETA", "RC", "STABLE")) { "RELEASE_STATUS must be DEV, BETA, RC or STABLE" } }
val prerelease: Int = versionProps.getProperty("PRERELEASE", "1").toInt()
val fullVersion: String = if (releaseStatus == "STABLE") baseVersion else "$baseVersion-${releaseStatus.lowercase()}.$prerelease"
val statusLabel: String = mapOf("DEV" to "Dev", "BETA" to "Beta", "RC" to "RC", "STABLE" to "")[releaseStatus]!!
// RC spells its display name dashed ("FlaK 0.9.0-RC-1", the naming this status was asked to use
// consistently everywhere); every other status keeps the established space-joined form unchanged.
val displayName: String =
    if (releaseStatus == "RC") "$appName $baseVersion-$statusLabel-$prerelease"
    else listOf(appName, baseVersion, statusLabel, if (releaseStatus == "STABLE") "" else prerelease.toString()).filter { it.isNotBlank() }.joinToString(" ")
val gitSha: String =
    runCatching {
        providers.exec { commandLine("git", "rev-parse", "--short", "HEAD"); isIgnoreExitValue = true }.standardOutput.asText.get().trim().ifBlank { "unknown" }
    }.getOrDefault("unknown")
val buildDate: String = LocalDate.now(ZoneOffset.UTC).toString()

// APK files carry the version: FlaK-0.9.0-dev.8-debug.apk / FlaK-0.9.0-dev.8-release.apk.
base { archivesName.set("$appName-$fullVersion") }

/** Bundles RELEASE_NOTES.md into the APK assets so "Що нового" shows the notes of this exact build. */
abstract class BundleReleaseNotes : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notes: RegularFileProperty

    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun bundle() {
        val dir = output.get().asFile
        dir.deleteRecursively()
        dir.mkdirs()
        notes.get().asFile.copyTo(dir.resolve("release_notes.md"))
    }
}

val bundleReleaseNotes = tasks.register<BundleReleaseNotes>("bundleReleaseNotes") { notes.set(rootProject.layout.projectDirectory.file("RELEASE_NOTES.md")) }

androidComponents { onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(bundleReleaseNotes, BundleReleaseNotes::output) } }

android {
    namespace = "dev.flak.ai"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.flak.ai"
        minSdk = 29
        targetSdk = 37
        versionCode = versionProps.getProperty("VERSION_CODE").toInt()
        versionName = fullVersion
        resValue("string", "app_name", displayName)
        buildConfigField("String", "APP_NAME", "\"$appName\"")
        buildConfigField("String", "RELEASE_STATUS", "\"$releaseStatus\"")
        buildConfigField("String", "DISPLAY_NAME", "\"$displayName\"")
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
    // Room schemas for JVM (Robolectric) migration tests; debug builds only.
    sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")
    buildFeatures { compose = true; buildConfig = true; resValues = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // No release keystore lives in the repository. With FLAK_KEYSTORE* set (see README →
            // Release build) the APK is store-signed; otherwise it is signed with the local debug
            // key so testers can install it (never publish such a build).
            signingConfig =
                System.getenv("FLAK_KEYSTORE")?.let { path ->
                    signingConfigs.create("release") {
                        storeFile = file(path)
                        storePassword = System.getenv("FLAK_KEYSTORE_PASSWORD")
                        keyAlias = System.getenv("FLAK_KEY_ALIAS")
                        keyPassword = System.getenv("FLAK_KEY_PASSWORD")
                    }
                } ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3.adaptive:adaptive:1.2.0")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("com.google.dagger:hilt-android:2.57.2")
    ksp("com.google.dagger:hilt-compiler:2.57.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("io.noties.markwon:ext-tasklist:4.6.2")
    implementation("io.noties.markwon:linkify:4.6.2")
    implementation("io.noties.markwon:syntax-highlight:4.6.2")
    implementation("io.noties:prism4j:2.0.0")
    compileOnly("io.noties:prism4j-bundler:2.0.0")
    annotationProcessor("io.noties:prism4j-bundler:2.0.0")
    implementation("io.noties.markwon:ext-latex:4.6.2")
    implementation("io.noties.markwon:inline-parser:4.6.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.hilt:hilt-navigation-compose:1.3.0")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("androidx.room:room-testing:2.8.5")
    testImplementation("androidx.work:work-testing:2.10.5")
    testImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.77.0")
    testImplementation("com.google.dagger:hilt-android-testing:2.57.2")
    kspTest("com.google.dagger:hilt-android-compiler:2.57.2")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.77.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-junit-rule:1.77.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.room:room-testing:2.8.5")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

configurations.all { exclude(group = "org.jetbrains", module = "annotations-java5") }
// Room exports schemas during KSP; include the current schema even on a clean first build.
tasks.matching { it.name == "mergeDebugAndroidTestAssets" }.configureEach { dependsOn("kspDebugKotlin") }
// Optional mirror for Robolectric's android-all download (set robolectricRepo in ~/.gradle/gradle.properties).
tasks.withType<Test>().configureEach {
    (project.findProperty("robolectricRepo") as String?)?.let { systemProperty("robolectric.dependency.repo.url", it) }
    // One JVM runs all ~1 730 tests: at 2g the full run ran out of heap in whichever UI test came late (4.2.0-rc.17).
    maxHeapSize = "3g"
    // Each test case's stdout in its own XML entry, so CI prints the output of the failed test only.
    reports.junitXml.isOutputPerTestCase = true
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
}
