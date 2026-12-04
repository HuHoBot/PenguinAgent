plugins {
    id("fabric-loom") version "1.9.2"
    id("java")
}

version = "1.0.0"
group = "agent.fabric"

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

dependencies {
    minecraft("com.mojang:minecraft:1.21.1")
    mappings("net.fabricmc:yarn:1.21.1+build.3:v2")
    modImplementation("net.fabricmc:fabric-loader:0.16.5")
    implementation(files("../../common/Bot/build/libs/common-Bot-2.2.0.jar"))
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.2.20")
    modImplementation("net.fabricmc.fabric-api:fabric-api:0.103.0+1.21.1")
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

tasks.processResources {
    filesMatching("fabric.mod.json") { expand("version" to project.version) }
}
