import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val local =
    Properties().apply {
        rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
    }

fun setting(name: String, fallback: String = "") =
    providers.gradleProperty(name).orNull ?: local.getProperty(name, fallback)

fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "dev.sceneview.samples.meshy"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.sceneview.samples.meshy"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        buildConfigField(
            "String",
            "MESHY_PROXY_URL",
            quoted(setting("meshyProxyUrl", "http://localhost:8787")),
        )
        buildConfigField("String", "MESHY_APP_TOKEN", quoted(setting("meshyAppToken")))
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    experimentalProperties["android.nativeLibraryAlignmentPageSize"] = "16k"
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(project(":meshy-client"))
    implementation(libs.serialization.json)
    implementation(libs.sceneview.ar)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.coroutines.android)
    testImplementation(testFixtures(project(":meshy-client")))
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.coroutines.test)
}
