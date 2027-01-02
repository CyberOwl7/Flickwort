// The plugins are loaded here once for all parts, because the Android plugin compiles Kotlin with the version it finds
// next to it.
plugins {
    id("com.android.application") version libs.versions.agp apply false
    kotlin("jvm") version libs.versions.kotlin apply false
    kotlin("plugin.compose") version libs.versions.kotlin apply false
}
