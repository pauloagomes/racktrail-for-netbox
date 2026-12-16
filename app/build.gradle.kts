import br.com.fieldcompanion.buildlogic.BuildVersion
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp) // Room code generation
    alias(libs.plugins.roborazzi) // JVM screenshot tests: recordRoborazziDebug / verifyRoborazziDebug
}

fun readProperties(path: String): Properties? =
    providers.fileContents(rootProject.layout.projectDirectory.file(path)).asText.orNull?.let { content ->
        Properties().apply { content.reader().use(::load) }
    }

val appVersion = BuildVersion.parse(readProperties("version.properties")?.getProperty("VERSION_NAME"))
val gitSha = if (rootProject.file(".git").exists()) {
    runCatching {
        providers.exec {
            workingDir(rootProject.projectDir)
            commandLine("git", "rev-parse", "--short=7", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim().takeIf { it.matches(Regex("[0-9a-f]{7,64}")) }
    }.getOrNull()
} else null

val localSigning = readProperties("keystore.properties")
fun signingValue(key: String): String? =
    providers.environmentVariable(key).orNull?.takeUnless { it.isBlank() }
        ?: localSigning?.getProperty(key)?.takeUnless { it.isBlank() }

val releaseKeystore = signingValue("FC_KEYSTORE_FILE")
val releaseStorePassword = signingValue("FC_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("FC_KEY_ALIAS")
val releaseKeyPassword = signingValue("FC_KEY_PASSWORD")
val sharedDebugKeystore = providers.environmentVariable("FC_DEBUG_KEYSTORE").orNull?.takeUnless { it.isBlank() }

android {
    namespace = "br.com.fieldcompanion"
    compileSdk = 36

    defaultConfig {
        applicationId = "br.com.fieldcompanion"
        minSdk = 26
        targetSdk = 36
        resourceConfigurations += listOf("en", "pt-rBR")
        versionCode = appVersion.code()
        versionName = appVersion.name()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        // AAPT2 also keeps the language-only fallback for a regional filter.
        additionalParameters += listOf("--exclude-configs", "pt")
    }

    signingConfigs {
        if (releaseKeystore != null && releaseStorePassword != null && releaseKeyAlias != null && releaseKeyPassword != null) {
            create("release") {
                storeFile = rootProject.file(releaseKeystore)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
        if (sharedDebugKeystore != null) {
            getByName("debug") {
                val sharedFile = rootProject.file(sharedDebugKeystore)
                if (sharedFile.isFile) {
                    storeFile = sharedFile
                } else {
                    logger.warn("FC_DEBUG_KEYSTORE não aponta para um arquivo existente. O build de debug usa o keystore padrão do Android SDK.")
                }
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-debug" + gitSha?.let { "+$it" }.orEmpty()
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests {
            // Robolectric screenshot tests need the merged resources, theme and strings.
            isIncludeAndroidResources = true
            all { it.maxHeapSize = "2g" }
        }
    }
}

// Reference screenshots are versioned next to the tests; diffs and reports go to build/outputs/roborazzi.
roborazzi {
    outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
}

// Room schemas (one JSON per version) are versioned in app/schemas, so every migration can be
// checked against the exact tables Room expects.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

if (android.signingConfigs.findByName("release") == null) {
    tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
        val artifact = if (name == "assembleRelease") "APK" else "AAB"
        doFirst { logger.warn("$artifact de release sem assinatura. Configure as quatro opções FC_KEYSTORE_* / FC_KEY_* para assiná-lo.") }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":netbox"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Encrypted local store (RFC §8.1): Room on SQLCipher through the androidx.sqlite factory.
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.sqlite)
    implementation(libs.sqlcipher.android)
    // Site downloads that outlive the screen and the process (RFC §8.1, FR-10).
    implementation(libs.androidx.work.runtime.ktx)
    // Asset-tag scanning on the Find screen (RFC §4.5): camera preview and frames for ML Kit's
    // bundled barcode model, which runs on the phone without network or Play services.
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.exifinterface)
    implementation(libs.mlkit.barcode.scanning)
    // Site packages (issue #16): registration QR code and the packages-only lock.
    implementation(libs.zxing.core)
    implementation(libs.androidx.biometric)

    // JVM screenshot tests (app/src/test): Robolectric renders Compose, Roborazzi records and compares PNGs.
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.work.testing) // long-running download job test
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    constraints {
        testImplementation(libs.bouncycastle) {
            because("Fixes GHSA-ghgq-7g74-28wp and related advisories; transitive via Robolectric tests")
        }
    }
    // ComponentActivity for the tests is declared in src/debug/AndroidManifest.xml (not exported).

    // RoomLocalStore runs the same LocalStoreContractTest as the in-memory store.
    androidTestImplementation(testFixtures(project(":core")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
