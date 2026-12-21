plugins {
    id("org.jetbrains.kotlin.jvm") version "2.4.0"
    id("org.jetbrains.intellij.platform") version "2.7.1"
}

group = "dev.rdlc"
version = "0.4.0"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        local(providers.gradleProperty("riderPath").orElse("/snap/rider/current").get())
        pluginVerifier()
    }
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    buildSearchableOptions = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
        }
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

val publishRenderer by tasks.registering(Exec::class) {
    inputs.files(fileTree("renderer") { exclude("**/bin/**", "**/obj/**") }, "tools/build-renderer.sh")
    outputs.dir(layout.buildDirectory.dir("renderer"))
    commandLine("bash", "tools/build-renderer.sh")
}

tasks.prepareSandbox {
    dependsOn(publishRenderer)
    from(publishRenderer) { into("${rootProject.name}/renderer") }
}

tasks.test {
    dependsOn(publishRenderer)
    systemProperty("rdlc.renderer", layout.buildDirectory.dir("renderer").get().asFile.absolutePath)
    inputs.dir(layout.buildDirectory.dir("renderer"))
}

val jdbcFiles = file("tools/drivers.sha256").readLines().map { it.substringAfterLast('/') }
val jdbcDrivers by tasks.registering(Exec::class) {
    inputs.files("tools/jdbc.py", "tools/drivers.sha256")
    outputs.files(jdbcFiles.map { layout.buildDirectory.file("drivers/$it") })
    commandLine("python3", "tools/jdbc.py")
}
tasks.prepareSandbox {
    from(jdbcDrivers) { into("${rootProject.name}/drivers") }
}
tasks.test {
    dependsOn(jdbcDrivers)
    inputs.files(jdbcDrivers)
}
