plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    application
}

version = "0.2.8"
tasks.processResources {
    val appVersion = project.version.toString()
    inputs.property("appVersion", appVersion)
    filesMatching("chatwith-version.txt") { expand("version" to appVersion) }
}
sourceSets.main {
    kotlin.srcDir("../shared/src/memoryUi/kotlin")
    resources.srcDir("../shared/model")
}
sourceSets.test { kotlin.srcDir("../shared/src/memoryTest/kotlin") }
application { mainClass.set("com.k1taproject.chatwith.MainKt") }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
dependencies {
    implementation(project(":shared"))
    implementation("org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.9.3")
    implementation("org.jetbrains.compose.material3:material3-desktop:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    testImplementation("junit:junit:4.13.2")
}

// Opt-in only. Neither test nor packaging depends on this task.
tasks.register<JavaExec>("liveMemoryTrial") {
    group = "verification"
    description = "Synthetic memory checks. Paid calls require --args=paid, --args=compare-paid or --args=history-paid."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.k1taproject.chatwith.LiveMemoryTrial")
    workingDir = rootDir
    systemProperty("file.encoding", "UTF-8")
}
