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

// 用錄好的骨架 CSV 重播步態引擎：./gradlew :domain:replay -Pcsv=... -Pout=... [-Pheight=170] [-Pyaw=40]
tasks.register<JavaExec>("replay") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.runsight.mobile.domain.ReplayKt")
    args(project.property("csv")!!, project.property("out")!!, project.findProperty("height") ?: "170", project.findProperty("yaw") ?: "40")
}
