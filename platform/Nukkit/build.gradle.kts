plugins {
    kotlin("jvm")
    id("java")
    id("com.gradleup.shadow")
}

// PowerNukkitX 运行时为 Java 17+。
java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }
kotlin { jvmToolchain(17) }

dependencies {
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation(project(":common-Bot"))
    compileOnly(files("libs/powernukkitx.jar"))
    testImplementation(kotlin("test"))
}

tasks.shadowJar {
    archiveBaseName.set("HuHoBot-Penguin-Nukkit")
    archiveVersion.set("2.2.0")
    archiveClassifier.set("")
    // common-Bot 全量打入；PNX 运行时由服务器提供
    dependencies { exclude(dependency("org.powernukkitx:.*")) }
}
