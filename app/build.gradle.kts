import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun resolveLocalSecret(key: String): String {
    val raw = localProps.getProperty(key) ?: System.getenv(key) ?: ""
    return raw.replace("\\", "\\\\").replace("\"", "\\\"")
}

android {
    namespace = "com.lix.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lix.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GEMINI_API_KEY", "\"${resolveLocalSecret("GEMINI_API_KEY")}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        aidl = false
        buildConfig = true
        shaders = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    sourceSets {
        getByName("test").kotlin.directories.add("src/sharedTest/java")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/java")
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        lintConfig = file("lint.xml")
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

composeCompiler {
    if (providers.gradleProperty("composeCompilerReports").map { it.equals("true", ignoreCase = true) }.getOrElse(false)) {
        reportsDestination = layout.buildDirectory.dir("compose_compiler")
        metricsDestination = layout.buildDirectory.dir("compose_compiler")
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
}

val allowWipeDeviceData = providers.gradleProperty("allowWipeDeviceData")
    .map { it.equals("true", ignoreCase = true) }
    .orElse(false)

tasks.configureEach {
    if (name.startsWith("connected") && name.endsWith("AndroidTest")) {
        val allowed = allowWipeDeviceData
        doFirst {
            if (!allowed.get()) {
                throw GradleException(
                    "Blocked $name because AGP uninstalls com.lix.app on teardown and wipes lix_sessions.db. " +
                        "Use `make android-test` instead, or pass -PallowWipeDeviceData=true on a disposable emulator.",
                )
            }
        }
    }
}

// These tests read files directly, including paths outside Gradle's JVM test classpath.
val guide = rootProject.file("AGENTS.md")
val linkedPaths = Regex("""\]\(([^)#\s]+)""").findAll(guide.readText())
    .map { it.groupValues[1] }
    .filterNot { "://" in it }
    .map { rootProject.file(it) }
    .toList()
val makefile = rootProject.file("Makefile")
val scannedSources = fileTree("src") {
    include("**/*.kt", "**/*.java", "**/*.xml", "**/*.json", "**/*.tsv", "**/*.txt")
}
tasks.withType<Test>().configureEach {
    inputs.files(guide, makefile, linkedPaths, scannedSources)
        .withPropertyName("repositoryChecks")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
