import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "kr.kopatcher.app"
    compileSdk = 35
    buildToolsVersion = "36.0.0"
    ndkVersion = "27.2.12479018"
    val localProps = Properties().apply {
        val lp = rootProject.file("local.properties")
        if (lp.isFile) lp.inputStream().use { load(it) }
    }
    if (localProps.getProperty("ndk.dir").isNullOrBlank()) {
        val resolvedNdkPath = listOfNotNull(
            providers.gradleProperty("kopatcher.ndkPath").orNull,
            localProps.getProperty("kopatcher.ndkPath"),
            System.getenv("ANDROID_NDK_HOME"),
            System.getenv("ANDROID_NDK_ROOT"),
        ).firstOrNull { it.isNotBlank() && file(it).isDirectory }
        if (resolvedNdkPath != null) {
            ndkPath = resolvedNdkPath
        }
    }

    defaultConfig {
        applicationId = "kr.kopatcher.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 33
        versionName = "2.3.1"

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    sourceSets {
        getByName("main") {
            assets.srcDirs("src/main/assets", "../out/engine/android/assets")
            jniLibs.srcDirs("../out/engine/android/jniLibs")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += listOf("zip")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
        }
    }
}

val syncLicenseAssets by tasks.registering(Copy::class) {
    from(rootProject.projectDir) {
        include("LICENSE", "NOTICE", "THIRD_PARTY_LICENSES/*")
    }
    into(layout.buildDirectory.dir("generated/kopatcher-licenses/assets/licenses"))
}

android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/kopatcher-licenses/assets"))

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(syncLicenseAssets)
    doFirst {
        val bundledDir = file("src/main/assets/bundled")
        val forbidden = bundledDir.listFiles { f -> f.name.startsWith("GCMod") }?.toList().orEmpty()
        check(forbidden.isEmpty()) {
            "Legacy GCMod bundled archives must not be packaged in KoPatcher 2.1.3+: ${forbidden.joinToString { it.name }}"
        }
    }
}

dependencies {
    implementation(files("../out/engine/android/libs/crypto.jar"))

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    implementation("com.android.tools.build:apksig:8.7.3")
    implementation("com.github.MorpheApp:ARSCLib:9b742c412d")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.79")
}
