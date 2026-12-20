plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }

dependencies {
    api(project(":domain"))
    api("com.squareup.okhttp3:okhttp:4.12.0")
    // Android supplies org.json. Use the JVM implementation only for compilation and tests.
    compileOnly("org.json:json:20240303")
    testImplementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
