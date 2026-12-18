// SPDX-License-Identifier: GPL-3.0-or-later
// Rhythm for Windows. Based on Rhythm by Anjishnu Nandi (https://github.com/cromaguy/Rhythm).
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Rhythm-Windows"
include(":desktopApp")
