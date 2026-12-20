plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val coreTag = providers.gradleProperty("coreVersion")
    .orElse(providers.fileContents(layout.projectDirectory.file("libs/core-version.txt")).asText.map { it.trim() })
    .getOrElse("dev")
require(coreTag.matches(Regex("[A-Za-z0-9._-]+")))
val buildNumber = providers.gradleProperty("buildNumber").getOrElse("100000").toInt()
val licenses = tasks.register<Sync>("bundleLicenses") {
    into(layout.buildDirectory.dir("generated/licenses"))
    from(rootProject.files("LICENSE", "NOTICE"))
    from(rootProject.file("third_party")) { into("third_party") }
    from("libs/licenses") { into("dependencies") }
}

android {
    namespace = "io.github.aiyou1124.yamabiko"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.aiyou1124.yamabiko"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "${coreTag.removePrefix("v")}-$buildNumber"
        buildConfigField("String", "CORE_VERSION", "\"$coreTag\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            if (file("libs/emulator-enabled").isFile) ndk { abiFilters += "x86_64" }
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/licenses"))
}
tasks.named("preBuild") { dependsOn(licenses) }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(files("libs/yamabiko.aar"))
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
