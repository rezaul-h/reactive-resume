import com.github.triplet.gradle.androidpublisher.ReleaseStatus

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
    alias(libs.plugins.play.publisher)
    // Collects the app's Gradle dependencies and their licences into R.raw.aboutlibraries.
    alias(libs.plugins.aboutlibraries)
}

// Only explicit publishing tasks use credentials; normal builds need no Play access.
play {
    serviceAccountCredentials.set(
        layout.file(providers.environmentVariable("RR_PLAY_CREDENTIALS_FILE").map { file(it) })
    )
    track.set("internal")
    releaseStatus.set(ReleaseStatus.DRAFT)
    defaultToAppBundles.set(true)
}

// Extra entries (vendored Material Symbols) live in apps/android/aboutlibraries.
aboutLibraries { collect { configPath = file("../aboutlibraries") } }

android {
    namespace = "me.rxresu"
    compileSdk = 37
    defaultConfig {
        applicationId = "me.rxresu"
        minSdk = 29
        targetSdk = 37
        versionCode = providers.gradleProperty("RR_BUILD_NUMBER").map(String::toInt).getOrElse(10)
        require(versionCode!! >= 10) { "RR_BUILD_NUMBER must be at least 10" }
        versionName = "1.1.0"
    }
    lint {
        enable += setOf("ContentDescription", "ClickableViewAccessibility")
        abortOnError = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    signingConfigs {
        create("release") {
            val signingPath =
                providers
                    .gradleProperty("RR_STORE_FILE")
                    .orElse(providers.environmentVariable("RR_STORE_FILE"))
            if (signingPath.isPresent) {
                storeFile = file(signingPath.get())
                storePassword =
                    providers
                        .gradleProperty("RR_STORE_PASSWORD")
                        .orElse(providers.environmentVariable("RR_STORE_PASSWORD"))
                        .orNull
                keyAlias =
                    providers
                        .gradleProperty("RR_KEY_ALIAS")
                        .orElse(providers.environmentVariable("RR_KEY_ALIAS"))
                        .orNull
                keyPassword =
                    providers
                        .gradleProperty("RR_KEY_PASSWORD")
                        .orElse(providers.environmentVariable("RR_KEY_PASSWORD"))
                        .orNull
            }
        }
    }
    buildTypes {
        release {
            if (signingConfigs.getByName("release").storeFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))
    implementation(libs.aboutlibraries.core)
    implementation(libs.play.update)
    implementation(libs.image.cropper)
    implementation(libs.reorderable)
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.material3)
    implementation(libs.navigation.suite)
    implementation(libs.adaptive)
    implementation(libs.navigation3)
    implementation(libs.browser)
    implementation(libs.coil)
    implementation(libs.coil.network)
    implementation(libs.serialization)
    implementation(libs.work)
    implementation(libs.zxing)
    implementation(libs.markdown)
    debugImplementation(libs.compose.tooling)
}

/** The web's font list (packages/fonts), packaged as an asset for Design's font pickers. */
abstract class CopyFontList : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val source: RegularFileProperty

    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        source.get().asFile.copyTo(assets.file("webfontlist.json").get().asFile, overwrite = true)
    }
}

val copyFontList =
    tasks.register<CopyFontList>("copyFontList") {
        source.set(
            rootProject.layout.projectDirectory.file("../../packages/fonts/src/webfontlist.json")
        )
        assets.set(layout.buildDirectory.dir("fontList"))
    }

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(copyFontList, CopyFontList::assets)
}
