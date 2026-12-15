// UNVERIFIED on devices: this module compiles and assembles (AGP 9.4.1, compileSdk 36) but has not
// run on a device. It needs an Android SDK (ANDROID_HOME or local.properties sdk.dir), so it is
// excluded from the default build (see settings.gradle.kts) and enabled with -PwithAndroid=true.
//
// AGP 9 compiles Kotlin sources itself (built-in Kotlin), so no separate kotlin-android plugin
// is applied. Built-in Kotlin uses whichever Kotlin Gradle Plugin is on this script's classpath;
// AGP 9.4 only brings KGP 2.2, which cannot read the Kotlin 2.4 metadata of :core and the stdlib,
// so the KGP version shared with :core (settings.gradle.kts) is put on the classpath unapplied.
plugins {
    id("com.android.library") version "9.4.1"
    kotlin("jvm") apply false
}

// Coordinates let a host app consume this module through includeBuild substitution.
group = "io.messag"
version = "0.1.0"

android {
    namespace = "com.msgmcp.cdp.android"
    compileSdk = 36

    defaultConfig {
        // java.util.Base64 (used by the core identity token inspector) needs API 26.
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    // JVM unit tests run under Robolectric, which needs the merged resources and manifest.
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    api(project(":core"))
    implementation("androidx.lifecycle:lifecycle-process:2.11.0")
    // Push (T33b): NotificationCompat and the POST_NOTIFICATIONS helpers.
    implementation("androidx.core:core:1.17.0")
    // api, because MsgmcpPushDelegate takes RemoteMessage and apps subclass the messaging service.
    // The app still applies the google-services plugin with its own google-services.json.
    api("com.google.firebase:firebase-messaging:25.1.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("androidx.test:core:1.7.0")
}
