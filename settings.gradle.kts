pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "DialMesh"

include(
    ":diagnostics",
    ":storage",
    ":protocol",
    ":security",
    ":codec",
    ":audio",
    ":bluetooth",
    ":routing",
    ":relay",
    ":call",
    ":messaging",
    ":app",
)
