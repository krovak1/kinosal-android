import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Pevný podpisový klíč → nové verze se nainstalují přes starou (bez odinstalace a ztráty nastavení).
// Klíč: tajemství KINOSAL_KEYSTORE_B64 + KINOSAL_KEYSTORE_PASS na GitHubu, nebo místně soubor keystore.properties
// (storeFile=…, storePassword=…) – obojí mimo git. Bez klíče se podepíše ladicím (jen pro testy).
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val ksFile = System.getenv("KINOSAL_KEYSTORE") ?: ksProps.getProperty("storeFile")
val ksPass = System.getenv("KINOSAL_KEYSTORE_PASS") ?: ksProps.getProperty("storePassword")

android {
    namespace = "cz.marek.kinosal"
    compileSdk = 35

    defaultConfig {
        applicationId = "cz.marek.kinosal"
        minSdk = 26
        targetSdk = 35
        versionCode = 32
        versionName = "2.6.3"
    }

    // VLC má nativní knihovny pro každý procesor → menší APK pro konkrétní procesor + univerzální pro jistotu
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (ksFile != null && ksPass != null && rootProject.file(ksFile).exists()) {
            create("release") {
                storeFile = rootProject.file(ksFile)
                storePassword = ksPass
                keyAlias = "kinosal"
                keyPassword = ksPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            pickFirsts += setOf("**/libc++_shared.so")
            useLegacyPackaging = true          // nativní knihovny VLC rozbalit (spolehlivější načtení)
        }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES")
            pickFirsts += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Přehrávač: jádro VLC (LibVLC) – přehraje téměř vše (DTS, TrueHD, AVI…, titulky ASS) a čte přímo smb://
    implementation("org.videolan.android:libvlc-all:3.6.5")
    // jen čtení dat ze Samby (SmbDataSource pro místní server LocalStream)
    implementation("androidx.media3:media3-common:1.5.0")
    implementation("androidx.media3:media3-datasource:1.5.0")

    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")       // hlídání nahrávání do cloudu na pozadí
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Samba (SMB2/3): smbj čte soubory, jcifs-ng vypisuje sdílení na serveru.
    // BouncyCastle jen jednou (jdk18on), ať nevzniknou duplicitní třídy.
    implementation("com.hierynomus:smbj:0.13.0") { exclude(group = "org.bouncycastle") }
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10") { exclude(group = "org.bouncycastle") }
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
}
