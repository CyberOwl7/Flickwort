buildscript {
    dependencies {
        // the Android plugin compiles Kotlin with the version it finds here
        classpath(kotlin("gradle-plugin", libs.versions.kotlin.get()))
    }
    repositories {
        mavenCentral()
    }
}

plugins {
    id("com.android.application") version libs.versions.agp
    kotlin("plugin.compose") version libs.versions.kotlin
}

android {
    namespace = "io.github.cyberowl7.tapling"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.cyberowl7.tapling"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        // This key is public on purpose, so preview builds from any machine can update each other.
        // It says nothing about who made an APK and must never sign a release.
        create("preview") {
            storeFile = file("preview.keystore")
            storePassword = "tapling-preview"
            keyAlias = "preview"
            keyPassword = "tapling-preview"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        create("preview") { // for trying Tapling before there are signed releases, installs next to them
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName("preview")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

/** Builds the Rust engine for every kind of phone. */
abstract class BuildEngine @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val minSdk: Property<Int>

    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndk: DirectoryProperty

    @get:Internal
    abstract val workspace: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        val host = if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
        val tools = ndk.get().dir("toolchains/llvm/prebuilt/$host/bin").asFile
        for ((abi, target, clang) in TARGETS) {
            exec.exec {
                workingDir = workspace.get().asFile
                environment("CARGO_TARGET_${target.uppercase().replace('-', '_')}_LINKER", "$tools/$clang${minSdk.get()}-clang")
                // Android 15 can use memory pages of 16 KB
                environment("CARGO_ENCODED_RUSTFLAGS", "-Clink-arg=-Wl,-z,max-page-size=16384")
                commandLine("cargo", "build", "--locked", "--release", "--package", "tapling-jni", "--target", target)
            }
            workspace.file("target/$target/release/libtapling.so").get().asFile
                .copyTo(output.file("$abi/libtapling.so").get().asFile, overwrite = true)
        }
    }

    private companion object {
        val TARGETS = listOf(
            Triple("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android"),
            Triple("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi"),
            Triple("x86_64", "x86_64-linux-android", "x86_64-linux-android"),
        )
    }
}

val buildEngine = tasks.register<BuildEngine>("buildEngine") {
    workspace = rootProject.layout.projectDirectory.dir("engine")
    sources.from(fileTree(workspace) { exclude("target") })
    minSdk = android.defaultConfig.minSdk
    ndkVersion = android.ndkVersion
    ndk = androidComponents.sdkComponents.ndkDirectory
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildEngine, BuildEngine::output)
    }
}

dependencies {
    implementation(project(":typing"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    testImplementation(kotlin("test-junit"))
}
