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
    namespace = "io.github.cyberowl7.flickwort"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.cyberowl7.flickwort"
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
            storePassword = "flickwort-preview"
            keyAlias = "preview"
            keyPassword = "flickwort-preview"
        }
        // The private release key stays outside the repository. scripts/_build.ps1 says where it is.
        create("release") {
            storeFile = System.getenv("FLICKWORT_KEYSTORE_FILE")?.let(::file)
            storePassword = System.getenv("FLICKWORT_KEYSTORE_PASSWORD")
            keyAlias = "flickwort"
            keyPassword = storePassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // without the key, release builds are unsigned and no phone installs them
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
        create("preview") { // for trying Flickwort before there are signed releases, installs next to them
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

    androidResources {
        // the engine reads these right from the APK, so that they take no memory of their own
        noCompress += "bin"
        // the libraries come in many more, and Android would pick one of those over a language that Flickwort has
        localeFilters += listOf("en", "de", "nl")
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
        error += "InconsistentArrays" // a list with fewer lines in one language, such as the tips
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
        val system = System.getProperty("os.name")
        val (host, clang) = when {
            system.startsWith("Windows") -> "windows-x86_64" to "clang.exe"
            system.startsWith("Mac") -> "darwin-x86_64" to "clang"
            else -> "linux-x86_64" to "clang"
        }
        val linker = ndk.get().file("toolchains/llvm/prebuilt/$host/bin/$clang").asFile.path
        for ((abi, target, clangTarget) in TARGETS) {
            val flags = listOf(
                "-Clink-arg=--target=$clangTarget${minSdk.get()}",
                "-Clink-arg=-Wl,-z,max-page-size=16384", // Android 15 can use memory pages of 16 KB
            )
            exec.exec {
                workingDir = workspace.get().asFile
                environment("CARGO_TARGET_${target.uppercase().replace('-', '_')}_LINKER", linker)
                environment("CARGO_ENCODED_RUSTFLAGS", flags.joinToString("\u001f"))
                commandLine("cargo", "build", "--locked", "--release", "--package", "flickwort-jni", "--target", target)
            }
            workspace.file("target/$target/release/libflickwort.so").get().asFile
                .copyTo(output.file("$abi/libflickwort.so").get().asFile, overwrite = true)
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

/** Turns the word lists into files that the engine can use without reading all of them first. */
abstract class PackWords @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val workspace: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun pack() {
        exec.exec {
            workingDir = workspace.get().asFile
            commandLine(
                "cargo", "run", "--locked", "--release", "--package", "flickwort-engine", "--bin", "pack-words",
                "--", "words", output.get().asFile.path,
            )
        }
    }
}

val packWords = tasks.register<PackWords>("packWords") {
    workspace = rootProject.layout.projectDirectory.dir("engine")
    sources.from(fileTree(workspace) { exclude("target") })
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
        variant.sources.assets?.addGeneratedSourceDirectory(packWords, PackWords::output)
    }
}

dependencies {
    implementation(project(":typing"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.autofill) // describes what logins from a password manager look like
    testImplementation(kotlin("test-junit"))
}
