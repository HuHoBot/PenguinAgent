plugins {
    kotlin("jvm")
    id("java")
    id("com.gradleup.shadow")
}

java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }
kotlin { jvmToolchain(17) }

dependencies {
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation(project(":common-Bot"))
    compileOnly(files("libs/allay-server.jar"))
    testImplementation(kotlin("test"))
}

tasks.shadowJar {
    archiveBaseName.set("HuHoBot-Penguin-Allay")
    archiveVersion.set("2.2.0")
    archiveClassifier.set("")
}
