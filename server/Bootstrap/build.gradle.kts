plugins {
    java
    id("com.gradleup.shadow")
}

repositories {
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    mavenCentral()
}

java.toolchain.languageVersion.set(JavaLanguageVersion.of(17))

dependencies {
    compileOnly("org.spigotmc:spigot-api:1.16.5-R0.1-SNAPSHOT")
    // OkHttp 3 is Java-only: the bootstrap does not need the Kotlin runtime.
    implementation("com.squareup.okhttp3:okhttp:3.14.9")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:3.14.9")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.yaml:snakeyaml:2.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.spigotmc:spigot-api:1.16.5-R0.1-SNAPSHOT")
}

// Offline release public key supplied by the project owner; the private key never enters CI.
val releaseKeyText = providers.gradleProperty("penguinReleasePublicKey")
    .orElse("MCowBQYDK2VwAyEAqXw6no1/+lFoFOT2TdH6d8uYNo2oCmuVjHp5QM/OBNY=").get()
val releaseKeyIdText = providers.gradleProperty("penguinReleaseKeyId").orElse("release-1").get()
val bootstrapVersion = project.version.toString()

tasks.processResources {
    inputs.property("releaseKey", releaseKeyText)
    inputs.property("releaseKeyId", releaseKeyIdText)
    inputs.property("pluginVersion", bootstrapVersion)
    expand(mapOf("version" to bootstrapVersion, "RELEASE_PUBLIC_KEY" to releaseKeyText,
        "RELEASE_KEY_ID" to releaseKeyIdText))
}

tasks.shadowJar {
    archiveFileName.set("HuHoBot-Penguin-Bootstrap-${project.version}.jar")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    relocate("okhttp3", "agent.bootstrap.libs.okhttp3")
    relocate("okio", "agent.bootstrap.libs.okio")
    relocate("com.google.gson", "agent.bootstrap.libs.gson")
    relocate("org.yaml.snakeyaml", "agent.bootstrap.libs.snakeyaml")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**")
}

tasks.build { dependsOn(tasks.shadowJar) }

val gatherJar = tasks.register<Copy>("gatherJar") {
    from(tasks.shadowJar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("gather-jar"))
}
tasks.shadowJar { finalizedBy(gatherJar) }
