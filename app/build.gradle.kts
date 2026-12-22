plugins {
    id("com.android.application") version "9.5.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.10"
}

val fieldAbi = providers.gradleProperty("fieldAbi").orNull
if (fieldAbi != null) {
    require(fieldAbi in setOf("arm64-v8a", "x86_64"))
    layout.buildDirectory.set(layout.projectDirectory.dir("build/field-$fieldAbi"))
}

val hrayMinify = providers.gradleProperty("hrayMinify").orNull?.toBoolean() ?: false
val hrayCompressNativeLibs = providers.gradleProperty("hrayCompressNativeLibs").orNull?.toBoolean() ?: true
val hraySideBySide = providers.gradleProperty("hraySideBySide").orNull?.toBoolean() ?: false
val releaseKeystore = System.getenv("HRAY_KEYSTORE")

android {
    namespace = "dev.xrayvpn"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    signingConfigs {
        // CI provides the release keystore through the environment; local builds stay unsigned.
        if (!releaseKeystore.isNullOrBlank()) create("hray") {
            storeFile = file(releaseKeystore)
            storePassword = System.getenv("HRAY_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("HRAY_KEY_ALIAS") ?: "hray"
            keyPassword = System.getenv("HRAY_KEY_PASSWORD")
                ?: System.getenv("HRAY_KEYSTORE_PASSWORD")
            enableV1Signing = false
            enableV2Signing = true
        }
    }

    buildTypes {
        debug {
            if (hraySideBySide) {
                applicationIdSuffix = ".preview"
                versionNameSuffix = "-preview"
                manifestPlaceholders["launcherLabel"] = "Hray Preview"
            }
            // Instrumentation and day-to-day debug builds stay unminified. Size-checked
            // field builds opt in with -PhrayMinify=true; AGP disables R8 optimization and
            // obfuscation for debuggable variants, so the size build is not debuggable.
            isMinifyEnabled = hrayMinify
            isShrinkResources = hrayMinify
            isDebuggable = !hrayMinify
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        release {
            // GitHub Actions publishes this build. The same size optimizations as the
            // field build, but never debuggable and signed with the release key.
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            signingConfig = signingConfigs.findByName("hray")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    packaging {
        jniLibs {
            // Store libgojni.so compressed and let the installer extract it. This cuts the
            // field APK by roughly 20 MB; the extracted ELF keeps its 16 KB segment alignment.
            useLegacyPackaging = hrayCompressNativeLibs
        }
    }

    androidResources {
        // The UI ships Russian strings only; library translations are unnecessary weight.
        localeFilters += "ru"
    }

    lint {
        // CI builds the signed field APK offline-equivalent; lint's separate Compose
        // desktop classpath is not part of the application build and may be unavailable.
        // Lint is run explicitly from the release workflow without blocking the artifact.
        checkReleaseBuilds = false
    }

    defaultConfig {
        applicationId = "dev.xrayvpn"
        manifestPlaceholders["launcherLabel"] = "@string/app_name"
        minSdk = 26
        targetSdk = 36
        versionCode = 66
        versionName = "1.2.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // A universal build would package every ABI from libXray.aar and approach 250 MB.
        // Default to the phone ABI; the emulator build explicitly requests x86_64.
        ndk.abiFilters += fieldAbi ?: "arm64-v8a"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

abstract class NativeNotices : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val notices: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun writeNotices() {
        val directory = output.dir("licenses").get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        notices.forEach { it.copyTo(directory.resolve(it.name), overwrite = true) }
    }
}

androidComponents.onVariants { variant ->
    val copyNotices = tasks.register<NativeNotices>("copy${variant.name.replaceFirstChar { it.uppercaseChar() }}NativeNotices") {
        notices.from(rootProject.fileTree(".") {
            include("LICENSE", "THIRD_PARTY_NOTICES.md")
            include("native/LICENSE-*", "native/README.md", "native/hray-*.patch")
        })
    }
    variant.sources.assets?.addGeneratedSourceDirectory(copyNotices, NativeNotices::output)
}

dependencies {
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.yaml:snakeyaml:2.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation(files("libs/libXray.aar"))
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
