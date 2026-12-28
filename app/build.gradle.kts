import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// ЕДИНСТВЕННОЕ место версий приложения. versionCode только растёт.
val appVersionCode = 77
val appVersionName = "0.13.29"
// Optional Google Drive integration. Android OAuth client is registered by package and SHA-1.
// TV limited-input credentials identify a public native client, not a confidential server.
val driveEnabled = providers.environmentVariable("PFM_DRIVE_ENABLED").orElse("false").get() == "true"
val driveTvId = providers.environmentVariable("PFM_DRIVE_TV_CLIENT_ID").orElse("").get()
val driveTvSecret = providers.environmentVariable("PFM_DRIVE_TV_CLIENT_SECRET").orElse("").get()
require(driveTvId.matches(Regex("[A-Za-z0-9._-]*")) && driveTvSecret.matches(Regex("[A-Za-z0-9._-]*")))

// Подпись release: keystore.properties (локально, вне Git) или переменные окружения CI.
// Ключ и пароли никогда не коммитятся.
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(propKey: String, envKey: String): String? =
    signingProps.getProperty(propKey) ?: System.getenv(envKey)

val releaseStoreFile = signingValue("storeFile", "PFM_STORE_FILE")
val hasReleaseSigning = releaseStoreFile != null && file(releaseStoreFile).exists()

android {
    namespace = "io.personal.filemanager"
    compileSdk = 37

    defaultConfig {
        // НЕИЗМЕННЫЙ идентификатор приложения: не менять после первой установки.
        applicationId = "io.personal.filemanager"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("boolean", "PFM_DRIVE_ENABLED", driveEnabled.toString())
        buildConfigField("String", "PFM_DRIVE_TV_CLIENT_ID", "\"$driveTvId\"")
        buildConfigField("String", "PFM_DRIVE_TV_CLIENT_SECRET", "\"$driveTvSecret\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = signingValue("storePassword", "PFM_STORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "PFM_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "PFM_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-debug"
            if (providers.gradleProperty("qaConsentPeer").isPresent) applicationIdSuffix = ".consentpeer"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    // Основной APK — arm64-v8a (vivo X300 Pro) + универсальный из тех же исходников (ТЗ §1).
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.gms:play-services-auth:21.4.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.zip4j)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.junrar)
    // zstd-jni — AAR с нативными .so (проверено: PT_LOAD align 16 КБ для всех ABI).
    implementation(libs.zstd.jni) { artifact { type = "aar" } }

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

// Скриншот-тесты (Robolectric) запускаются отдельно: ./gradlew testDebugUnitTest -Pscreenshots --tests "*ScreenshotTest"
tasks.withType<Test>().configureEach {
    if (!project.hasProperty("screenshots")) exclude("**/ScreenshotTest*")
    // Robolectric (SDK 36) на JDK 21 обращается к внутренним классам JDK.
    jvmArgs(
        "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
    )
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
