import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Release signing comes from outside the repo: either environment variables (CI) or a
// keystore.properties file whose path is given by -PjournalKeystoreProps=... / the
// JOURNAL_KEYSTORE_PROPS env var. Without either, release builds fall back to the debug key.
val signingProps: Properties? = run {
    val path = (findProperty("journalKeystoreProps") as String?) ?: System.getenv("JOURNAL_KEYSTORE_PROPS")
    path?.let { p -> file(p).takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use(::load) } } }
}
fun signingValue(key: String, env: String): String? = signingProps?.getProperty(key) ?: System.getenv(env)

// Monotonic version code so every sideloaded APK installs over the previous one.
val gitCommitCount: Int = runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
        .standardOutput.asText.get().trim().toInt()
}.getOrDefault(1)

android {
    namespace = "io.github.justoplane.dailyjournal"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.justoplane.dailyjournal"
        minSdk = 29
        targetSdk = 37
        versionCode = gitCommitCount
        versionName = "0.1.$gitCommitCount"
    }

    signingConfigs {
        val storeFilePath = signingValue("storeFile", "JOURNAL_KEYSTORE_FILE")
        if (storeFilePath != null) {
            create("release") {
                storeFile = file(storeFilePath)
                storePassword = signingValue("storePassword", "JOURNAL_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "JOURNAL_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "JOURNAL_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            resValue("string", "app_name", "Daily Journal")
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            resValue("string", "app_name", "Daily Journal (debug)")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime.ktx)
    implementation(libs.datastore.preferences)

    implementation(libs.play.services.auth)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
