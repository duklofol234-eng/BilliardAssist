plugins {
    alias(libs.plugins.android.application) apply false

    // AGP 9 компилирует Kotlin сам, плагин kotlin-android не нужен.
    // Эта строка только задаёт версию Kotlin Gradle Plugin.
    alias(libs.plugins.kotlin.jvm) apply false
}
