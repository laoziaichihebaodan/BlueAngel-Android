import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * BlueAngel glasses companion app.
 *
 * Depends on the mcumgr-ble library for SMP-based OTA (DFU) and implements
 * the proprietary SEL/LUX protocol for business features (data sync,
 * calibration, settings, notifications).
 */

plugins {
    alias(libs.plugins.nordic.android.application)
    alias(libs.plugins.nordic.kotlin)
    alias(libs.plugins.nordic.feature.hilt)
    alias(libs.plugins.ksp)
    id("androidx.room")
}

android {
    namespace = "com.bluebank.blueangel"

    defaultConfig {
        applicationId = "com.bluebank.blueangel"
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        viewBinding = true
    }

    room {
        schemaDirectory("$projectDir/schemas")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

dependencies {
    // McuMgr BLE transport + managers (OTA / DFU).
    implementation(project(":mcumgr-ble"))

    // AndroidX - View system
    implementation(libs.androidx.activity)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.material)
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // Navigation (View system)
    implementation("androidx.navigation:navigation-fragment:2.9.8")
    implementation("androidx.navigation:navigation-ui:2.9.8")

    // Lifecycle
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    // Hilt (provided by nordic.feature.hilt plugin: hilt-android + compiler)
    implementation(libs.hilt.ext.work)
    ksp(libs.hilt.ext.compiler)

    // WorkManager
    implementation(libs.androidx.work.ktx)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // BLE scanner compat
    implementation(nordic.compat.scanner)

    // JSON for MCUboot ZIP manifest
    implementation(libs.gson)

    // Timber & logging
    implementation(libs.slf4j.timber)
    implementation(nordic.log.timber)
    implementation(nordic.kotlin.log.timber)

    // Test
    testImplementation(libs.junit4)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.runner)
}

