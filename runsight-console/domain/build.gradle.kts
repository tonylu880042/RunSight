// 純 Kotlin 模組：引入任何 Android 類別都會編譯失敗，以此保證 Domain 層零框架依賴。
plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
