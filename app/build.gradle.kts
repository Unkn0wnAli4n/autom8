import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "dev.autom8"
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    // The assistant's face and voice helpers, drawn by both the phone app and the watch app.
    sourceSets["main"].kotlin.srcDir("../shared/src")
    defaultConfig {
        applicationId = "dev.autom8"
        minSdk = 26
        targetSdk = 37
        versionCode = 33
        versionName = "0.10.16"
        buildConfigField("String","LITERT_VERSION","\"2.3.2\"")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    // Two editions from the same code. github: everything, updates itself from the GitHub releases. play: what Google Play
    // allows (no self-update, no watch installer, no SMS), updated by Play. See Edition.kt.
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"; isDefault = true
            buildConfigField("String", "STORE", "\"github\"")
            // Where the app looks for newer versions of itself: a GitHub "owner/name" with releases (autom8.updateRepo in gradle.properties). Empty: it never looks.
            buildConfigField("String", "UPDATE_REPO", "\"${(project.findProperty("autom8.updateRepo") as String?).orEmpty()}\"")
        }
        create("play") {
            dimension = "store"
            buildConfigField("String", "STORE", "\"play\"")
            buildConfigField("String", "UPDATE_REPO", "\"\"")
        }
    }
    // Release builds are signed with your own key: copy keystore.properties.example to keystore.properties and fill it in.
    // Without it, release builds come out unsigned and debug builds work as usual.
    val keys = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs { if (keys != null) create("release") { storeFile = file(keys.getProperty("storeFile")); storePassword = keys.getProperty("storePassword"); keyAlias = keys.getProperty("keyAlias"); keyPassword = keys.getProperty("keyPassword") } }
    buildTypes { release { isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"); if (keys != null) signingConfig = signingConfigs.getByName("release") } }
    testOptions { unitTests.isReturnDefaultValues = true }
    externalNativeBuild {cmake {path=file("src/main/cpp/CMakeLists.txt");version="3.31.6"}}
    androidResources {noCompress += listOf("cact", "apk")}
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { jniLibs.excludes += "**/libOpenCL.so"; jniLibs.useLegacyPackaging = true; resources.excludes += listOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/DEPENDENCIES", "META-INF/NOTICE.md", "META-INF/LICENSE.md") }
}
ksp { arg("appfunctions:aggregateAppFunctions", "true") }
kotlin { jvmToolchain(21); compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("party.iroiro.luajava:lua54:4.1.0")
    runtimeOnly("party.iroiro.luajava:android:4.1.0:lua54@aar")
    implementation("io.github.rosemoe:editor:0.24.7")
    implementation("io.github.rosemoe:language-textmate:0.24.7")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    // Official Anthropic SDK for the native Claude provider.
    implementation("com.anthropic:anthropic-java:3.3.0")
    // On-device Gemini Nano through Android AICore (ML Kit GenAI Prompt API).
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta5")
    // On-device OCR for the screen agent (text in games, web views and custom-drawn apps that accessibility can't see).
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // QR codes: read from the screen or an image on the device, and Google's own camera scanner (no camera permission needed).
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // The link to Autom8 on a Wear OS watch.
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    // Putting Autom8 on a watch that doesn't have it yet: an adb client for the watch's wireless debugging, and the TLS it pairs with.
    // Google Play Billing: the one-time add-on unlock, in the Play build only.
    "playImplementation"("com.android.billingclient:billing:8.0.0")
    "githubImplementation"("com.github.MuntashirAkon:libadb-android:3.1.1")
    "githubImplementation"("org.conscrypt:conscrypt-android:2.5.3")
    "githubImplementation"("org.bouncycastle:bcprov-jdk15to18:1.81")
    // Email over IMAP and SMTP (the user's own account, straight from the phone).
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
    // App Functions: lets Gemini and other agents run automations by voice.
    implementation("androidx.appfunctions:appfunctions:1.0.0-alpha09")
    implementation("androidx.appfunctions:appfunctions-service:1.0.0-alpha09")
    ksp("androidx.appfunctions:appfunctions-compiler:1.0.0-alpha09")
    implementation("com.google.ai.edge.litert:litert:2.3.2")
    // Since LiteRT 2.3 the OpenCL/GPU accelerator ships separately; without it "GPU" silently runs on the CPU.
    implementation("com.google.ai.edge.litert:litert-gpu:2.3.2")
    // Audio8 0.1B voice (ONNX graphs) on the CPU.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.31.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// The watch app travels inside the GitHub release build of the phone app (assets/watch/autom8-watch.apk), so the phone can update
// the watch by itself: see watch/WatchUpdate.kt. Debug builds carry none.
androidComponents { onVariants(selector().withBuildType("release").withFlavor("store" to "github")) { v -> v.sources.assets?.addGeneratedSourceDirectory(tasks.register<WatchAppAssets>("watchAppAssets${v.name.replaceFirstChar { it.uppercase() }}") { apk.set(project(":wear").layout.buildDirectory.file("outputs/apk/release/wear-release.apk")); dependsOn(":wear:assembleRelease") }, WatchAppAssets::out) } }
abstract class WatchAppAssets : DefaultTask() {
    @get:InputFile abstract val apk: RegularFileProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun copy() { val dir = out.get().asFile.resolve("watch"); dir.mkdirs(); apk.get().asFile.copyTo(dir.resolve("autom8-watch.apk"), overwrite = true) }
}
