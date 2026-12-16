import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties
import java.text.SimpleDateFormat
import java.util.Date

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// 每次构建求值一次，跟着 BuildConfig 进 APK：装到手机上也能看出这个包是哪天打的。
// 注意别开 configuration cache，否则这个时间会被缓存固定住。
val buildTimeStamp: String = SimpleDateFormat("yyyy-MM-dd HH:mm").format(Date())

val signingProperties = Properties().apply {
    val localFile = rootProject.file("keystore.properties")
    if (localFile.isFile) localFile.inputStream().use { load(it) }
}
val starpickStore = (System.getenv("STARPICK_RELEASE_KEYSTORE") ?: signingProperties.getProperty("storeFile"))
    ?.let { rootProject.file(it) }
val starpickStorePassword = System.getenv("STARPICK_RELEASE_PASSWORD_FILE")
    ?.let { rootProject.file(it).takeIf(File::isFile)?.readText()?.trimEnd('\r', '\n') }
    ?: signingProperties.getProperty("storePassword")
val starpickAlias = "starpick-release"
val releaseSigningReady = starpickStore?.isFile == true && !starpickStorePassword.isNullOrEmpty()
val pinnedSigner = rootProject.file("signing/release-cert.sha256")
fun expectedFingerprint(): String = pinnedSigner.readText().trim().lowercase().also {
    check(it.matches(Regex("[a-f0-9]{64}"))) { "Invalid Starpick release certificate fingerprint." }
}

val verifyReleaseSigningIdentity = tasks.register("verifyReleaseSigningIdentity") {
    group = "verification"
    notCompatibleWithConfigurationCache("Signing verification uses local credentials.")
    doLast {
        check(releaseSigningReady) { "Starpick release signing is not configured. See docs/release.md." }
        val password = requireNotNull(starpickStorePassword).toCharArray()
        try {
            val store = KeyStore.getInstance("PKCS12")
            requireNotNull(starpickStore).inputStream().use { store.load(it, password) }
            check(store.isKeyEntry(starpickAlias) && store.getKey(starpickAlias, password) != null) {
                "Starpick release key is not available under the expected alias."
            }
            val actual = MessageDigest.getInstance("SHA-256")
                .digest(store.getCertificate(starpickAlias).encoded)
                .joinToString("") { "%02x".format(it) }
            check(actual == expectedFingerprint()) { "Starpick release key does not match the pinned certificate." }
        } finally {
            password.fill('\u0000')
        }
    }
}

val releaseApk = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
val verifyReleaseApk = tasks.register("verifyReleaseApk") {
    group = "verification"
    notCompatibleWithConfigurationCache("APK verification runs against the built file.")
    doLast {
        val apk = releaseApk.get().asFile
        check(apk.isFile) { "Starpick release APK is missing." }
        val sdkProperties = Properties().apply {
            val localFile = rootProject.file("local.properties")
            if (localFile.isFile) localFile.inputStream().use { load(it) }
        }
        val sdk = requireNotNull(sdkProperties.getProperty("sdk.dir")
            ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")) {
            "Android SDK path is not configured."
        }
        val jar = File(sdk, "build-tools").listFiles().orEmpty()
            .map { File(it, "lib/apksigner.jar") }.filter { it.isFile }
            .maxByOrNull { it.parentFile.parentFile.name }
            ?: error("Android SDK apksigner is unavailable.")
        val java = File(System.getProperty("java.home"), "bin/" +
            if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
        val process = ProcessBuilder(
            java.absolutePath, "-jar", jar.absolutePath, "verify", "--print-certs", apk.absolutePath,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        check(process.waitFor() == 0) { "Starpick APK signature verification failed." }
        val signers = Regex("(?i)certificate SHA-256 digest:\\s*([a-f0-9:]+)").findAll(output)
            .map { it.groupValues[1].replace(":", "").lowercase() }.toSet()
        check(signers == setOf(expectedFingerprint())) { "Starpick APK signer does not match the pinned certificate." }
    }
}
tasks.configureEach {
    if (name == "preReleaseBuild") dependsOn(verifyReleaseSigningIdentity)
    if (name == "assembleRelease") finalizedBy(verifyReleaseApk)
}

android {
    namespace = "com.starpick.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.starpick.app"
        minSdk = 26
        targetSdk = 36
        // versionCode 必须与 updater 的 TagScheme（major*1e6 + minor*1e3 + patch）一致，
        // 否则 GitHub tag 折算值永远小于已装版本，更新检查会误判为「已是最新」。
        // 从这里自动推导，避免手写错位数（0.8.1 曾误写成 8100，应为 8001）。
        val appVersion = "0.9.57"
        val seg = appVersion.split(".").map { it.toInt() }
        versionCode = seg[0] * 1_000_000 + seg[1] * 1_000 + seg[2]
        versionName = appVersion
        buildConfigField("String", "BUILD_TIME", "\"$buildTimeStamp\"")
    }

    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = starpickStore
                storeType = "PKCS12"
                storePassword = starpickStorePassword
                keyAlias = starpickAlias
                keyPassword = starpickStorePassword
            }
        }
    }

    buildTypes {
        release {
            if (releaseSigningReady) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.activity.compose)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource)
    implementation(libs.media3.database)
    implementation(libs.media3.ui)

    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    // GitHub Release 应用内自升级（Maven Central）。
    implementation(libs.cuculus.update)
    implementation(libs.okhttp)
    // SDK 带 coroutines-core，但不带 Android Dispatchers.Main 实现。
    implementation(libs.kotlinx.coroutines.android)

    testImplementation("junit:junit:4.13.2")
}
