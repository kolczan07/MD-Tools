plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Wartości z -P (GitHub Actions) lub domyślne (lokalnie)
val propVersionName: String = (project.findProperty("versionName") as String?) ?: "2.6"
val propVersionCode: Int = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 15

// Keystore: lokalnie release.jks w root projektu, w CI ścieżka z env KEYSTORE_FILE
val ksFile = file(System.getenv("KEYSTORE_FILE") ?: "${rootDir}/release.jks")

android {
    namespace = "pl.mdinstal.narzedzia"
    compileSdk = 34

    defaultConfig {
        applicationId = "pl.mdinstal.narzedzia"
        minSdk = 24
        targetSdk = 34
        versionCode = propVersionCode
        versionName = propVersionName

        // Repo updatera — na sztywno, zawsze to samo (kolczan07/MD-Tools)
        // LibVLC jest duży — tylko nowoczesne telefony (arm64), żeby nie pompować pliku APK.
        ndk { abiFilters += listOf("arm64-v8a") }

        buildConfigField("String", "UPDATE_REPO", "\"kolczan07/MD-Tools\"")
    }

    signingConfigs {
        create("release") {
            storeFile = ksFile
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
            keyAlias = System.getenv("KEY_ALIAS") ?: "mdinstal"
            keyPassword = System.getenv("KEY_PASSWORD") ?: ""
        }
    }

    buildTypes {
        debug {
            // Ten sam podpis co release => debug aktualizuje zainstalowaną aplikację (dane zostają).
            // Bez keystore (np. lokalnie) zostaje zwykły podpis debug.
            if (ksFile.exists()) signingConfig = signingConfigs.getByName("release")
        }
        release {
            // R8 wyłączony: wydanie v5.8 ze zmniejszonym kodem nie uruchamiało się na telefonie.
            // Przed ponownym włączeniem przetestować APK release na urządzeniu.
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipeExtractor korzysta z java.time i innych API nowszych niż minSdk 24
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    // JavaMail i activation niosą te same pliki licencji — bierzemy pierwszy z brzegu.
    packaging {
        resources {
            pickFirsts += listOf("META-INF/NOTICE.md", "META-INF/LICENSE.md", "META-INF/NOTICE", "META-INF/LICENSE", "META-INF/DEPENDENCIES")
        }
    }
    // composeOptions USUNIĘTE — od Kotlina 2.0 plugin sam dobiera wersję kompilatora

    applicationVariants.all {
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val vName = versionName ?: "1.0"
            val vCode = versionCode.toString()
            output.outputFileName = "MD-INSTAL-${vName}-${vCode}.apk"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")

    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.fragment:fragment-ktx:1.6.2")

    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.0")

    // Media3 (radio w tle — masz już RadioService)
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("androidx.media3:media3-session:1.3.1")

    // Podgląd kamer Hikvision (SADP): VLC, bo ExoPlayer psuje adres RTSP z hasłem zawierającym @
    implementation("org.videolan.android:libvlc-all:3.6.0")

    // Powiadomienia o nowej poczcie (sprawdzanie w tle co ok. 15 min)
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    // Poczta: IMAP + SMTP (JavaMail dla Androida)
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")

    // YouTube Music: wyszukiwanie i adresy strumieni audio bez reklam (ta sama biblioteka co w NewPipe)
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    // Updater — HTTP + JSON
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")

    // Kopia przypisań kontrahentów na Google Drive (autoryzacja konta Google)
    implementation("com.google.android.gms:play-services-auth:21.2.0")
}