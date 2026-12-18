plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.artkashin.aiwalkingguide"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.artkashin.aiwalkingguide"
        manifestPlaceholders["guideLabel"] = "AI Walking Guide"
        manifestPlaceholders["returnScheme"] = "aiwalkingguide"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "0.3.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (providers.gradleProperty("voiceModelSmoke").isPresent) {
        sourceSets.getByName("androidTest").java.srcDir("src/voiceModelSmoke/java")
        sourceSets.getByName("androidTest").assets.srcDir(rootProject.file(".voice-model"))
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        debug {
            val personal = providers.gradleProperty("personalTts").orNull == "true"
            buildConfigField("boolean", "PERSONAL_TTS", personal.toString())
            if (personal) {
                applicationIdSuffix = ".lab"
                manifestPlaceholders["guideLabel"] = "Гид рядом · Тест"
                manifestPlaceholders["returnScheme"] = "aiwalkingguidelab"
            }
        }
        release { buildConfigField("boolean", "PERSONAL_TTS", "false") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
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
