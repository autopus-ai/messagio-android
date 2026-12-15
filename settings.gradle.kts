// The core module is plain Kotlin/JVM so `./gradlew test` runs on any machine with JDK 21.
// The android module needs the Android Gradle Plugin and an Android SDK, neither of which is
// available in CI or on most contributor machines, so it is included only on request
// (-PwithAndroid=true).
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
    // Versions only; each module applies the plugin itself. Declaring the Kotlin plugin in the
    // root build script instead would load it into the root classloader, where it cannot see the
    // Android Gradle Plugin loaded by :android, and AGP 9's built-in Kotlin then fails to apply
    // (NoClassDefFoundError: com/android/build/gradle/api/BaseVariant).
    plugins {
        kotlin("jvm") version "2.4.20"
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "messagio-android"

include(":core")

// Only an explicit opt-in includes it: an ANDROID_HOME left over on a runner must not turn
// the default `./gradlew test` into a build that needs the Android Gradle Plugin.
if (providers.gradleProperty("withAndroid").orNull == "true") {
    include(":android")
}
