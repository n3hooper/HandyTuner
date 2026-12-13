import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val shizukuTag = "v13.6.0"
val shizukuApk = "shizuku-$shizukuTag.r1086.2650830c-release.apk"
val shizukuSha256 = "6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f"
val shizukuAssets = layout.buildDirectory.dir("generated/shizuku-companion/assets")
val bundledShizuku = shizukuAssets.map { it.file("shizuku/bundled.apk") }

android {
    namespace = "com.electric.handytuner"
    compileSdk = 34
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "com.electric.handytuner"
        minSdk = 33
        targetSdk = 33
        versionCode = 30
        versionName = "0.15.0-beta"
        resValue("string", "bundled_shizuku_apk", shizukuApk)
    }
    // Release key lives outside the repo; its path and password are in local.properties (git-ignored).
    val local = Properties().apply { rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load) }
    signingConfigs {
        local.getProperty("releaseStoreFile")?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = local.getProperty("releaseStorePassword")
                keyAlias = local.getProperty("releaseKeyAlias")
                keyPassword = local.getProperty("releaseStorePassword")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // R8 drops unused code (mostly material-icons-extended): 53 MB -> a few MB. Framework reflection
            // (ServiceManager) and manifest components are safe; add keep rules to proguard-rules.pro if needed.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
    // Compose is for the app's own screens only; the always-on :overlay process uses plain Views.
    buildFeatures { compose = true; aidl = true }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    // F-Droid: don't embed dependency metadata in the APK/AAB.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")   // already in the APK via :pulse; R8 keeps only the icons used
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation(project(":pulse"))   // PULSE engine (merge-plan.md)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // Android's org.json is a stub in JVM tests; not shipped
}

// The licence texts ship inside the app (About → Licenses), copied from the repo so there is one copy of each.
val legalAssets = tasks.register<Copy>("legalAssets") {
    from(rootProject.file("LICENSE")) { rename { "LICENSE.txt" } }
    from(rootProject.file("NOTICE.md")) { rename { "NOTICE.txt" } }
    from(rootProject.file("pulse/NOTICE.md")) { rename { "NOTICE-PULSE.txt" } }
    from(rootProject.file("licenses"), rootProject.file("pulse/licenses"))
    into(layout.buildDirectory.dir("generated/legal/legal"))
}

// Bundle the original signed APK as an asset so Android can install Shizuku as its own package.
val fetchShizukuApk = tasks.register("fetchShizukuApk") {
    val url = "https://github.com/RikkaApps/Shizuku/releases/download/$shizukuTag/$shizukuApk"
    inputs.property("url", url)
    inputs.property("sha256", shizukuSha256)
    outputs.file(bundledShizuku)
    doLast {
        val target = bundledShizuku.get().asFile
        val temporary = temporaryDir.resolve(shizukuApk)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val connection = URI(url).toURL().openConnection().apply {
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            DigestInputStream(connection.getInputStream(), digest).use { input ->
                temporary.outputStream().use { input.copyTo(it) }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual == shizukuSha256) { "Bundled Shizuku APK has the wrong SHA-256" }
            target.parentFile.mkdirs()
            Files.move(temporary.toPath(), target.toPath(), REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/legal").get().asFile)
android.sourceSets["main"].assets.srcDir(shizukuAssets.get().asFile)
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(legalAssets, fetchShizukuApk)
}

