plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The folder with the key releases are signed with, and its password: `-PreleaseKey=<folder>`. Never in this repo.
val releaseKey = providers.gradleProperty("releaseKey").orNull?.let { File(it) }

android {
    namespace = "io.github.titandrive.otterdo"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.titandrive.otterdo"
        minSdk = 29
        targetSdk = 37
        versionCode = 3
        versionName = "0.1.2"
    }

    signingConfigs {
        if (releaseKey != null) create("release") {
            val secret = File(releaseKey, "password").readText().trimEnd('\n')
            storeFile = File(releaseKey, "release.p12")
            storeType = "pkcs12"
            storePassword = secret
            keyAlias = "otterdo"
            keyPassword = secret
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the release key, the debug key: enough to install it yourself.
            signingConfig = signingConfigs.getByName(if (releaseKey != null) "release" else "debug")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // Compose for the settings screen only, built from the same parts as the Obsidian widget's.
    // The widget itself, its sheets and the sync use the platform alone.
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

/**
 * The widget's layouts once more with a picture in place of each text, for words
 * the app draws itself, as the launcher cannot be relied on for the font. The same ids and sizes, so there is one set to keep.
 */
abstract class DrawnLayouts : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val layouts: ConfigurableFileCollection
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun make() {
        val dir = out.get().dir("layout").asFile.apply { deleteRecursively(); mkdirs() }
        for (f in layouts) {
            val text = Regex("<TextView([^>]*)/>").replace(f.readText()) { m ->
                val own = m.groupValues[1].lines().filterNot { Regex("android:(fontFamily|textSize|textColor|textStyle|text|singleLine|maxLines|maxWidth|ellipsize|includeFontPadding|gravity)=").containsMatchIn(it) }
                    .joinToString("\n").trimEnd()
                val scale = if (m.value.contains("gravity=\"center\"")) "centerInside" else "fitStart"
                "<ImageView$own\n android:scaleType=\"$scale\" />"
            }
            File(dir, f.nameWithoutExtension + "_drawn.xml").writeText(text)
        }
    }
}

val drawnLayouts = tasks.register<DrawnLayouts>("drawnLayouts") {
    layouts.from(listOf("widget_today", "widget_row", "widget_heading", "widget_part", "widget_clear", "widget_habits", "widget_habit", "widget_ring", "widget_habit_line", "widget_ring_small", "widget_habits_tiny", "widget_issues", "widget_issue", "widget_repo", "widget_more").map { "src/main/res/layout/$it.xml" })
}
androidComponents { onVariants { it.sources.res?.addGeneratedSourceDirectory(drawnLayouts, DrawnLayouts::out) } }
