// Plugin versions are declared in settings.gradle.kts (pluginManagement) and applied per module,
// so each module resolves only what it needs: the default build needs nothing beyond the Kotlin
// JVM plugin, and the Android plugin is only resolved when :android is included.
