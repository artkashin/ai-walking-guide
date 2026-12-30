import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.artkashin.aiwalkingguide"
    compileSdk = 36
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.artkashin.aiwalkingguide"
        manifestPlaceholders["guideLabel"] = "AI Walking Guide"
        manifestPlaceholders["returnScheme"] = "aiwalkingguide"
        minSdk = 26
        targetSdk = 36
        // Signed APKs and bundles built from the same commit use the same Android upgrade code.
        // Count seconds since 2020 UTC so the code stays below Play's 2,100,000,000 limit.
        versionCode = providers.gradleProperty("guideCommitTime").orNull?.let {
            val code = it.toLong() - 1_577_836_800L
            require(code in 8L..2_100_000_000L)
            code.toInt()
        } ?: 7
        versionName = "0.5.4" + providers.gradleProperty("phoneBuild").orNull?.let { number ->
            require(number.matches(Regex("[0-9]+")))
            "-build-$number"
        }.orEmpty()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (providers.gradleProperty("voiceModelSmoke").isPresent) {
        sourceSets.getByName("androidTest").java.srcDir("src/voiceModelSmoke/java")
        sourceSets.getByName("androidTest").assets.srcDir(rootProject.file(".voice-model"))
    }
    buildFeatures {
        compose = true
    }
    if (providers.gradleProperty("catalogTest").isPresent) {
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".catalog"
            manifestPlaceholders["guideLabel"] = "Гид · Каталог"
            manifestPlaceholders["returnScheme"] = "aiwalkingguidecatalog"
            isDebuggable = false
        }
    }
    if (providers.gradleProperty("groupTest").isPresent) {
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".group"
            manifestPlaceholders["guideLabel"] = "Гид · Группа"
            manifestPlaceholders["returnScheme"] = "aiwalkingguidegroup"
            isDebuggable = false
        }
    }
    // The signed personal build can accept a user-supplied key in memory.
    if (providers.gradleProperty("livePhone").isPresent) {
        buildTypes.getByName("debug") { isDebuggable = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":m02s"))
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("com.nimbusds:nimbus-jose-jwt:10.10")
    implementation("com.alphacephei:vosk-android:0.3.75")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Keep synthetic Compose captures with the existing manual emulator reports.
val collectWalkCaptures by tasks.registering(Copy::class) {
    from(layout.buildDirectory.dir("outputs/connected_android_test_additional_output")) {
        include("**/walk-*.png")
    }
    into(layout.buildDirectory.dir("reports/androidTests/captures"))
}
tasks.matching { it.name == "connectedDebugAndroidTest" }.configureEach {
    finalizedBy(collectWalkCaptures)
}
// Download only on build hosts. Both the engine and Russian model ship inside the APK.
val piperDir = layout.buildDirectory.dir("piper")
val piperAar = piperDir.map { it.file("sherpa.aar") }
val voiceAssets = piperDir.map { it.dir("assets") }
val preparePiper by tasks.registering {
    val engineHash = "9f065fe6f2cab09fd48eaa580097293e077637ad53a5e89c5c58a36509386ac7"
    val voiceHash = "7636793307f634ce54c6e65528a91a61683114f1a6635a08caf64ba6c54e6a63"
    val ruslanHash = "93b9f8c7b34c1420bdc253a0ce5ab1cb6b6be2e8fa26c1f3b36c6189233c3e7e"
    inputs.property("ruslan", ruslanHash)
    inputs.property("engine", engineHash)
    inputs.property("voice", voiceHash)
    outputs.file(piperAar)
    outputs.dir(voiceAssets)
    doLast {
        fun download(path: String, expected: String): File {
            val file = File(gradle.gradleUserHomeDir, "caches/walking-voice/$expected")
            file.parentFile.mkdirs()
            fun valid(f: File) = f.isFile && MessageDigest.getInstance("SHA-256")
                .digest(f.readBytes()).joinToString("") { "%02x".format(it) } == expected
            if (valid(file)) return file
            check(!gradle.startParameter.isOffline) { "Build once online to cache the voice." }
            val temp = File.createTempFile("voice", ".tmp", file.parentFile)
            try {
                val url = URI("https://github.com/k2-fsa/sherpa-onnx/releases/download/$path").toURL()
                url.openConnection().apply { connectTimeout = 30000; readTimeout = 120000 }
                    .getInputStream().use { src -> temp.outputStream().use { src.copyTo(it) } }
                check(valid(temp)) { "Invalid SHA-256 for $path" }
                temp.copyTo(file, overwrite = true)
            } finally { temp.delete() }
            return file
        }
        download("v1.13.3/sherpa-onnx-static-link-onnxruntime-1.13.3.aar", engineHash)
            .copyTo(piperAar.get().asFile, overwrite = true)
        val model = download("tts-models/vits-piper-ru_RU-dmitri-medium-int8.tar.bz2", voiceHash)
        val ruslan = download("tts-models/vits-piper-ru_RU-ruslan-medium-int8.tar.bz2", ruslanHash)
        project.sync {
            from(tarTree(resources.bzip2(ruslan))) { exclude("**/espeak-ng-data/**") }
            from(tarTree(resources.bzip2(model)))
            into(voiceAssets)
        }
    }
}
tasks.named("preBuild").configure { dependsOn(preparePiper) }
android.sourceSets.getByName("main").assets.srcDir(voiceAssets)
dependencies { implementation(files(piperAar).builtBy(preparePiper)) }
