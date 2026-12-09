plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
    alias(libs.plugins.openapi.generator)
}

android {
    namespace = "at.example.einkauf.data"
    // okhttp-android 5.5 needs API 37, Compose 1.13 needs 37.1 (targetSdk stays 36).
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isReturnDefaultValues = true
}

room {
    schemaDirectory("$projectDir/schemas")
}

// Generated API client (SPEC §3): openapi-generator, generator kotlin, library jvm-retrofit2, kotlinx_serialization.
val openApiOut = layout.buildDirectory.dir("generated/openapi")
openApiGenerate {
    generatorName.set("kotlin")
    library.set("jvm-retrofit2")
    inputSpec.set(rootProject.file("../openapi/openapi.yaml").absolutePath)
    outputDir.set(openApiOut.get().asFile.absolutePath)
    packageName.set("at.example.einkauf.api")
    configOptions.set(
        mapOf(
            "serializationLibrary" to "kotlinx_serialization",
            "useCoroutines" to "true",
            "dateLibrary" to "string",
            "enumPropertyNaming" to "UPPERCASE",
            "omitGradleWrapper" to "true",
            "sourceFolder" to "src/main/kotlin",
        ),
    )
    generateApiTests.set(false)
    generateModelTests.set(false)
    generateApiDocumentation.set(false)
    generateModelDocumentation.set(false)
}
tasks.named("openApiGenerate") {
    // ApiFactory replaces the generated ApiClient (which would need okhttp logging-interceptor).
    // Resolved into a provider here so the action does not capture the build script (configuration cache).
    val generatedApiClient = openApiOut.map { it.file("src/main/kotlin/at/example/einkauf/api/infrastructure/ApiClient.kt") }
    doLast { generatedApiClient.get().asFile.delete() }
}
tasks.named("preBuild") { dependsOn("openApiGenerate") }
// AGP 9: generated sources are registered through the Variant API (openApiGenerate runs before preBuild).
androidComponents {
    onVariants { variant ->
        // A static source directory must exist at configuration time; on a clean checkout it is created
        // empty here and filled by openApiGenerate before compilation (preBuild depends on it).
        layout.buildDirectory.dir("generated/openapi/src/main/kotlin").get().asFile.mkdirs()
        variant.sources.kotlin?.addStaticSourceDirectory("build/generated/openapi/src/main/kotlin")
    }
}

dependencies {
    api(project(":core"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    api(libs.kotlinx.serialization.json)
    api(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.retrofit.scalars)
    api(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.work.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

// LiveBackendTest runs only with -Deinkauf.liveUrl=http://127.0.0.1:3000 (backend running).
tasks.withType<Test>().configureEach {
    systemProperty("einkauf.liveUrl", System.getProperty("einkauf.liveUrl") ?: "")
}
