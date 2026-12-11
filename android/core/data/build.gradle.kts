import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Android library: transport + persistence layer (see DataModule.kt for the plan).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.hapi.data"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // `MonotonicClock` reads Android's boot uptime (`SystemClock.elapsedRealtime`)
        // in production, and the mockable `android.jar` throws on every framework
        // call it does not stub. Returning the framework's defaults keeps the JVM
        // suite honest about elapsed time: the tests that measure it pass their own
        // monotonic reading (HubClock, SseEngine, UsageQuotaStore all take one), and
        // a test that keeps the production default sees a standing zero — monotonic,
        // just not moving.
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            // Golden fixtures live at the repo root (outside the Gradle root
            // dir); the pagination conformance suite replays them against the
            // real MessageWindowStore (same wiring as :core:protocol).
            test.systemProperty(
                "hapi.fixtures.dir",
                rootDir.parentFile.resolve("shared/fixtures").absolutePath,
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":core:protocol"))
    // OkHttp types (OkHttpClient, Authenticator) appear in the public API
    // surface (HubSession, TokenAuthenticator constructors).
    api(libs.okhttp)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // MachineLabelStore: the machine id → name cache is one `hapi_prefs` entry
    // (the key the settings backup transfers), so it shares the app-wide store.
    api(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    implementation(libs.okhttp.sse)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.turbine)
}
