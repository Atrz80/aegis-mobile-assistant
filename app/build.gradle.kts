plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    jacoco
}
android {
    namespace = "com.arengineering.aegis"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.arengineering.aegis"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Vosk ships native libs per ABI; Pixel (arm64) + CI emulator
        // (x86_64) only, so the APK does not carry dead ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildTypes {
        debug {
            // JaCoCo coverage for unit + Robolectric tests (CI gate).
            enableUnitTestCoverage = true
        }
        release { isMinifyEnabled = true; isShrinkResources = true }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests {
            // Robolectric needs merged Android resources on the JVM.
            isIncludeAndroidResources = true
        }
    }
}
jacoco { toolVersion = "0.8.12" }
tasks.register<JacocoReport>("jacocoDebugReport") {
    dependsOn("testDebugUnitTest")
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    val debugTree = fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) {
        exclude("**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*")
    }
    classDirectories.setFrom(debugTree)
    sourceDirectories.setFrom(files("src/main/java"))
    executionData.setFrom(fileTree(layout.buildDirectory) {
        include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
        include("jacoco/testDebugUnitTest.exec")
    })
}
dependencies {
    // Offline speech: Vosk (Apache-2.0) streaming STT ES/JA. Models
    // are downloaded on demand, never bundled. See NOTICE and
    // docs/offline-speech.md. Sherpa-ONNX KWS is a documented seam
    // until its AAR/Spanish-model licence blocker clears.
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
