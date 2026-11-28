rootProject.name = "chalk"
include(":core", ":server")
// :app (Android) is added by the Android worker.
pluginManagement { repositories { gradlePluginPortal(); google(); mavenCentral() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
