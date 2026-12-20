// 視覺層：色票、字體、HUD 元件。只吃基本型別，不依賴 domain，換 Echelon 視覺只動這個模組。
plugins {
    id("com.android.library")
    kotlin("plugin.compose")
}

android {
    namespace = "com.runsight.designsystem"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    api(platform("androidx.compose:compose-bom:2025.10.01"))
    api("androidx.compose.material3:material3")
}
