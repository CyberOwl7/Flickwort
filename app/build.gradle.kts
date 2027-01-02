import com.android.build.api.artifact.SingleArtifact
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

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

// While it makes a release, scripts/_build.ps1 has the new version in FLICKWORT_VERSION.
val appVersion: String = System.getenv("FLICKWORT_VERSION")?.ifEmpty { null }
    ?: Properties().apply { rootProject.file("version.properties").inputStream().use(::load) }.getProperty("VERSION_NAME")

/**
 * 1.2.3 gives 1020399, and its betas and release candidates come before it: 1.2.3-beta.4 gives 1020304, 1.2.3-rc.1 gives
 * 1020351. So every version installs over the ones before. scripts/_version.ps1 does the same sum.
 */
fun versionCodeOf(version: String): Int {
    val parts = Regex("""(\d{1,3})\.(\d{1,2})\.(\d{1,2})(?:-(beta|rc)\.(\d{1,2}))?""").matchEntire(version)
        ?: error("'$version' in version.properties is not a version like 1.2.3, 1.2.3-beta.4 or 1.2.3-rc.1")
    val (major, minor, patch, kind, number) = parts.destructured
    val build = when (kind) {
        "beta" -> number.toInt()
        "rc" -> 50 + number.toInt()
        else -> 99
    }
    require(kind.isEmpty() || number.toInt() in 1..48) { "The number after beta or rc in '$version' has to be 1 to 48" }
    return major.toInt() * 1_000_000 + minor.toInt() * 10_000 + patch.toInt() * 100 + build
}

android {
    namespace = "io.github.cyberowl7.flickwort"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.cyberowl7.flickwort"
        minSdk = 29
        targetSdk = 36
        versionCode = versionCodeOf(appVersion)
        versionName = appVersion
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

    // Two apps from the same code. They have different ids, so that an update can never bring the network permission to
    // someone who chose the app without it.
    flavorDimensions += "edition"
    productFlavors {
        create("offline") { // Flickwort (AIO): has all languages and no network permission, which CheckOffline makes sure of
            dimension = "edition"
            isDefault = true
        }
        create("online") { // the regular Flickwort: only has English, downloads the other languages, and updates itself
            dimension = "edition"
            applicationIdSuffix = ".online"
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
        localeFilters += listOf("en", "de", "nl", "es", "ru", "af")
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

/** Downloads the networks that translate, unless an earlier build did, and makes sure that they are the right ones. */
abstract class FetchTranslations : DefaultTask() {
    /** Says for each file its SHA-256 and where it is. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val list: RegularFileProperty

    @get:Input
    abstract val languages: ListProperty<String>

    /** Keeps them for all builds on this computer. */
    @get:Internal
    abstract val cache: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun fetch() {
        val folder = output.get().asFile
        folder.listFiles().orEmpty().forEach(File::delete)
        val lines = list.get().asFile.readLines().filterNot { it.startsWith("#") }.map { it.split(' ') }
        for (name in languages.get().flatMap(Files::ofTranslation)) {
            val (_, sha256, path) = lines.find { it[0] == name } ?: error("$name is not in ${list.get()}")
            val kept = cache.file(sha256).get().asFile
            if (!kept.exists()) download(path, sha256, kept)
            kept.copyTo(File(folder, name))
        }
    }

    private fun download(path: String, sha256: String, to: File) {
        logger.lifecycle("Downloading $path")
        to.parentFile.mkdirs()
        val part = File.createTempFile("translation", null, to.parentFile)
        try {
            GZIPInputStream(URI("$SOURCE/$path").toURL().openStream()).use { from -> part.outputStream().use(from::copyTo) }
            check(Files.sha256(part) == sha256) { "$path is not the file that this version of Flickwort was made with" }
            check(part.renameTo(to) || to.exists()) { "$to can't be written" }
        } finally {
            part.delete()
        }
    }

    private companion object {
        const val SOURCE = "https://storage.googleapis.com/moz-fx-translations-data--303e-prod-translations-data"
    }
}

object Files {
    /** What it takes to translate [language] to English and back. All others are translated by way of English. */
    fun ofTranslation(language: String) =
        listOf("translate_${language}_en", "translate_en_$language").flatMap { listOf("$it.model", "$it.pieces") }

    fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}

/**
 * Makes the downloads for the online edition, one for each language that is not in it and one for each that it can
 * translate, and the list that goes into the app. The app only takes files that have the SHA-256 in this list, so whoever
 * trusts the app can trust its downloads.
 */
abstract class PackLanguages : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val files: ConfigurableFileCollection

    @get:Input
    abstract val languages: ListProperty<String>

    @get:Input
    abstract val translated: ListProperty<String>

    /** The folder with languages.txt, which says for each download how large it is and what is in it. */
    @get:OutputDirectory
    abstract val list: DirectoryProperty

    @get:OutputDirectory
    abstract val downloads: DirectoryProperty

    @TaskAction
    fun pack() {
        downloads.get().asFile.listFiles().orEmpty().forEach(File::delete) // also those of languages that are gone
        // not every language has all kinds
        val words = languages.get().map { language -> Triple(language, "language-$language", KINDS.map { "${it}_$language.bin" }) }
        val translations = translated.get().map { Triple("translation-$it", "translation-$it", Files.ofTranslation(it)) }
        val lines = (words + translations).flatMap { (id, download, names) ->
            val parts = names.mapNotNull { name -> files.find { it.name == name } }
            val zip = downloads.file("$download.zip").get().asFile
            ZipOutputStream(zip.outputStream().buffered()).use { out ->
                for (part in parts) {
                    out.putNextEntry(ZipEntry(part.name).apply { time = 0 })
                    part.inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            listOf("$id ${zip.length()}") + parts.map { "${it.name} ${it.length()} ${Files.sha256(it)}" }
        }
        list.file("languages.txt").get().asFile.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    companion object {
        val KINDS = listOf("words", "context", "net", "marks", "commas", "grammar")
    }
}

/** Stops the build if the offline edition asks for any permission, for example because a library brought one. */
abstract class CheckOffline : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifest: RegularFileProperty

    /** The same file again. Being a step on the way to the APK, this can't be skipped. */
    @get:OutputFile
    abstract val checked: RegularFileProperty

    /** Its own permissions start with this. They only say that no other app can send it certain messages. */
    @get:Input
    abstract val applicationId: Property<String>

    @TaskAction
    fun check() {
        val file = manifest.get().asFile
        val elements = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("*")
        val asked = List(elements.length) { elements.item(it) }
            .filter { it.nodeName.startsWith("uses-permission") }
            .map { it.attributes.getNamedItem("android:name").nodeValue }
            .filterNot { it.startsWith(applicationId.get() + ".") }
        check(asked.isEmpty()) { "The offline edition must not ask for permissions, but it asks for ${asked.joinToString()}" }
        file.copyTo(checked.get().asFile, overwrite = true)
    }
}

/** The languages that the online edition downloads. English is always there, so that it works right away. */
val downloadedLanguages = listOf("de", "nl", "es", "ru", "af")

/** The languages that can be translated on the phone, besides English. The networks of each add 46 MB to the offline edition. */
val translatedLanguages = listOf("de", "nl", "es", "ru", "af")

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

val fetchTranslations = tasks.register<FetchTranslations>("fetchTranslations") {
    list = layout.projectDirectory.file("translations.txt")
    languages = translatedLanguages
    cache = gradle.gradleUserHomeDir.resolve("caches/flickwort-translations")
}

val packLanguages = tasks.register<PackLanguages>("packLanguages") {
    languages = downloadedLanguages
    translated = translatedLanguages
    files.from(packWords.map { it.output.asFileTree })
    files.from(fetchTranslations.map { it.output.asFileTree })
    files.from(fileTree("src/main/assets") { include(downloadedLanguages.flatMap { language -> PackLanguages.KINDS.map { "${it}_$language.bin" } }) })
    downloads = layout.buildDirectory.dir("outputs/languages")
}

androidComponents {
    onVariants(selector().withFlavor("edition" to "offline")) { variant ->
        val name = variant.name.replaceFirstChar(Char::uppercase)
        val check = tasks.register<CheckOffline>("check${name}HasNoPermissions") { applicationId = variant.applicationId }
        variant.artifacts.use(check).wiredWithFiles(CheckOffline::manifest, CheckOffline::checked)
            .toTransform(SingleArtifact.MERGED_MANIFEST)
        variant.sources.assets?.addGeneratedSourceDirectory(fetchTranslations, FetchTranslations::output)
    }
    onVariants(selector().withFlavor("edition" to "online")) { variant ->
        variant.androidResources.ignoreAssetsPatterns.addAll(
            downloadedLanguages.flatMap { language -> PackLanguages.KINDS.map { "${it}_$language.bin" } },
        )
        variant.sources.assets?.addGeneratedSourceDirectory(packLanguages, PackLanguages::list)
    }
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
    implementation(libs.customview) // tells screen readers what is on the keys
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.json) // Android's own does nothing in tests
}
