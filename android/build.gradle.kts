plugins {
    id("com.android.library") version "9.2.0"
}

// Mirrors the module the PAM CLI generates from pam-native.plugin.json, plus the
// plugin's instrumented tests.
android {
    namespace = "dev.pam.contacts"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("src/main/AndroidManifest.xml")
            kotlin.directories.add("src/main/kotlin")
        }
        getByName("debug") {
            // Like pam-native plugin:harness, the harness turns every option on: the debug
            // variant (the one the instrumented tests run) also merges the sms option.
            manifest.srcFile("src/sms/AndroidManifest.xml")
        }
        getByName("androidTest") {
            kotlin.directories.add("src/androidTest/kotlin")
        }
    }

    testOptions {
        // Host apps target 36: the test APK must too, so Android 11+ package visibility applies.
        targetSdk = 36
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

dependencies {
    api(project(":plugin-api"))
    testImplementation("junit:junit:4.13.2")
    // android.jar only has org.json stubs; the JVM tests read the picked items as JSON.
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // Drives the system contact picker, which runs in another app.
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}

// Keep framework sources read-only: plugin-api outputs live in this harness.
subprojects {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("subprojects/$name"))
}
