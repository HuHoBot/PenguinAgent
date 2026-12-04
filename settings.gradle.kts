pluginManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/public")
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("plugin.lombok") version "2.4.21"
    }
}

include(":common-Bot")
project(":common-Bot").projectDir = file("common/Bot")

include(":server-AdapterCommon")
project(":server-AdapterCommon").projectDir = file("server/AdapterCommon")

include(":server-Spigot")
project(":server-Spigot").projectDir = file("server/Spigot")

include(":server-Proxy")
project(":server-Proxy").projectDir = file("server/Proxy")

rootProject.name = "HuHoBotPenguin"

include(":platform-Nukkit")
project(":platform-Nukkit").projectDir = file("platform/Nukkit")
include(":platform-Allay")
project(":platform-Allay").projectDir = file("platform/Allay")
