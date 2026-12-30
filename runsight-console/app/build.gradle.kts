plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

android {
    namespace = "com.runsight.console"
    compileSdk = 36

    defaultConfig {
        // FitOS 以 packageName + 簽章 SHA-256 開通存取權，改名前先通知 FitOS 團隊。
        applicationId = "com.ucaremedi.runsight"
        minSdk = 26
        targetSdk = 36
        versionCode = 11
        versionName = "0.3.4"
        // 雲端中繼基底網址（含 /runsight/v1），預設為 Cloud Run 上的正式中繼（runsight-relay/deploy_cloudrun.sh）。
        // 連本機中繼：-Prunsight.relayUrl=ws://10.0.2.2:8787/runsight/v1（只有 debug 版允許明文）。留空 = 步態用 Mock。
        val relayUrl = providers.gradleProperty("runsight.relayUrl")
            .getOrElse("wss://runsight-relay-423399763263.asia-east1.run.app/runsight/v1")
        buildConfigField("String", "RELAY_URL", "\"$relayUrl\"")
    }

    // 正式簽章：密碼放 ~/.gradle/gradle.properties（runsight.releaseStoreFile / StorePassword / KeyAlias / KeyPassword），
    // 不進 repo。沒設時 release 照舊產出未簽章 APK。換金鑰 = 換 SHA-256，要先請 FitOS 團隊重新開通。
    val storeFile = providers.gradleProperty("runsight.releaseStoreFile").orNull
    if (storeFile != null) {
        signingConfigs.create("release") {
            this.storeFile = file(storeFile)
            storePassword = providers.gradleProperty("runsight.releaseStorePassword").get()
            keyAlias = providers.gradleProperty("runsight.releaseKeyAlias").get()
            keyPassword = providers.gradleProperty("runsight.releaseKeyPassword").get()
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        noCompress += "m4a"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":domain"))
    implementation(files("libs/FitOSEquipmentSDK-release.aar"))

    implementation(project(":designsystem"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(kotlin("test-junit5"))
    testImplementation("org.json:json:20240303")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> { useJUnitPlatform() }
