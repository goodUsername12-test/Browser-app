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

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // AndroidX JavaScriptEngine needs the Android Guava variant. Keep unrelated
        // project and plugin resolution on the original repositories.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            content {
                includeGroup("com.google.guava")
                includeGroup("com.google.errorprone")
                includeGroup("com.google.code.findbugs")
                includeGroup("com.google.j2objc")
                includeGroup("org.checkerframework")
                includeGroup("org.sonatype.oss")
            }
        }
        mavenCentral()
        maven("https://maven.mozilla.org/maven2/")
    }
}

rootProject.name = "Fable Browser"

include(":app", ":local-bloxd")
