plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(21)
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.okhttp)
    api(libs.coroutines.core)
    api(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.coroutines.test)
    testFixturesImplementation(libs.junit)
    testFixturesImplementation(libs.mockwebserver)
    testFixturesImplementation(libs.coroutines.test)
}

tasks.test {
    providers.gradleProperty("meshyProxyUrl").orNull?.let { url ->
        systemProperty("MESHY_PROXY_URL", url)
    }
}
