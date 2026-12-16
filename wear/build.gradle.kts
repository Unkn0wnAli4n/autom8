import java.util.Properties
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Autom8 on the wrist. It has to carry the phone app's package name and signing key: that's how the watch and the phone
// recognise each other's app and let them exchange messages.
val watchVersion: Int = (fileTree("src").files + listOf(file("build.gradle.kts")))
    .maxOf { it.lastModified() }.let { ((it / 1000 - 1767225600L) / 60).toInt() }
android {
    namespace = "dev.autom8.wear"
    compileSdk = 37
    // The assistant's face and voice helpers, drawn by both the phone app and the watch app.
    sourceSets["main"].kotlin.srcDir("../shared/src")
    defaultConfig {
        applicationId = "dev.autom8"
        minSdk = 30
        targetSdk = 36
        // The phone app carries this app and updates the watch when its copy is newer, so the number has to go up with
        // every change without anyone remembering to raise it: it is the time the newest source file was last changed
        // (minutes since 2026). The same sources always give the same number.
        versionCode = watchVersion
        versionName = "0.10.8"
    }
    // Signed with the same key as the phone app (keystore.properties), or the debug key when there is none.
    val keys = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs { if (keys != null) create("release") { storeFile = file(keys.getProperty("storeFile")); storePassword = keys.getProperty("storePassword"); keyAlias = keys.getProperty("keyAlias"); keyPassword = keys.getProperty("keyPassword") } }
    buildTypes {
        // The build that goes on the watch: shrunk and optimised (the plain debug build takes seconds to open on a watch),
        // signed with the same key as the phone app so the two still recognise each other.
        release { isMinifyEnabled = true; isShrinkResources = false   // (resource shrinking would drop wear.xml, which is how the phone finds this app)
            signingConfig = signingConfigs.getByName(if (keys != null) "release" else "debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(21); compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
dependencies {
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.wear.compose:compose-material:1.7.2")
    implementation("androidx.wear.compose:compose-foundation:1.7.2")
    implementation("androidx.wear.tiles:tiles:1.6.2")
    implementation("androidx.wear.protolayout:protolayout:1.4.2")
    implementation("androidx.wear.protolayout:protolayout-material:1.4.2")
    implementation("androidx.health:health-services-client:1.1.0")
    implementation("androidx.concurrent:concurrent-futures:1.3.0")
    implementation("com.google.guava:guava:33.4.0-android")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.foundation:foundation")
    // The live voice conversation on the watch.
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
}
