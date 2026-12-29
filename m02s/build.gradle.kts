plugins { id("com.android.application") }

android {
    namespace = "com.artkashin.aiwalkingguide.m02s"
    compileSdk = 36
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.artkashin.aiwalkingguide.m02s"
        minSdk = 26
        targetSdk = 36
        versionCode = 3 + (providers.gradleProperty("m02sBuild").orNull?.toInt() ?: 0)
        versionName = "0.2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies { testImplementation("junit:junit:4.13.2") }
