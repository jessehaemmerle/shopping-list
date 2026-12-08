plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
    alias(libs.plugins.openapi.generator)
}

android {
    namespace = "at.example.einkauf.data"
    compileSdk = 36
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
    doLast { openApiOut.get().file("src/main/kotlin/at/example/einkauf/api/infrastructure/ApiClient.kt").asFile.delete() }
}
tasks.named("preBuild") { dependsOn("openApiGenerate") }
// AGP 9: generated sources are registered through the Variant API (openApiGenerate runs before preBuild).
androidComponents {
    onVariants { variant ->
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
