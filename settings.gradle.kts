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
        // Restrict Google's mirror of Central to the runtime and test families which
        // reached the Central rate limit. Keep plugin resolution unchanged.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            content {
                includeGroup("com.google.guava")
                includeGroup("com.google.errorprone")
                includeGroup("com.google.code.findbugs")
                includeGroup("com.google.j2objc")
                includeGroup("org.checkerframework")
                includeGroup("org.sonatype.oss")
                includeGroup("com.google.dagger")
                includeGroup("org.hamcrest")
                includeGroup("org.hamcrest.external")
                includeGroup("javax.inject")
                includeGroup("junit")
                includeGroup("com.google.code.gson")
                includeGroup("com.squareup")
                includeGroup("net.bytebuddy")
            }
        }
        mavenCentral()
        maven("https://maven.mozilla.org/maven2/")
    }
}

rootProject.name = "Fable Browser"

include(":app", ":local-bloxd")
