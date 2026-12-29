pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    maven {
      url = uri(".local-toolchain/signal/maven")
      content { includeModule("com.android.tools", "desugar_jdk_libs")
                includeModule("com.android.tools", "desugar_jdk_libs_configuration") }
    }
    google()
    mavenCentral()
  }
}

rootProject.name = "InnerCircle"

include(":app")
