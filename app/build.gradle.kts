plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.readly"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.readly"
        minSdk = 34
        targetSdk = 37
        versionCode = 4
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

abstract class ReleaseNotesAsset : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelog: RegularFileProperty

    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val code: Property<Int>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val sections = changelog.get().asFile.readText().replace("\r\n", "\n")
            .split(Regex("(?m)^## ")).drop(1)
        val notes = sections.single { it.substringBefore('\n').trim() == version.get() }
            .substringAfter('\n', "").trim()
        require(notes.isNotBlank() && notes.length <= 16_000) { "Invalid release notes length" }
        outputDirectory.file("release-notes.txt").get().asFile.apply {
            parentFile.mkdirs()
            writeText("${code.get()}\n$notes\n")
        }
    }
}

val changelogFile = rootProject.layout.projectDirectory.file("CHANGELOG.md")
androidComponents.onVariants { variant ->
    val output = variant.outputs.single()
    val generator = tasks.register<ReleaseNotesAsset>("generate${variant.name.replaceFirstChar(Char::uppercaseChar)}ReleaseNotes") {
        changelog.set(changelogFile)
        version.set(output.versionName)
        code.set(output.versionCode)
    }
    variant.sources.assets!!.addGeneratedSourceDirectory(generator, ReleaseNotesAsset::outputDirectory)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.fragment)
    implementation(libs.readium.shared)
    implementation(libs.readium.streamer)
    implementation(libs.readium.navigator)
    implementation(libs.junrar)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
