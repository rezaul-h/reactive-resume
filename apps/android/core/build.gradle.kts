plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.serialization)
    alias(libs.plugins.openapi)
    alias(libs.plugins.ksp)
}

android {
    namespace = "me.rxresu.core"
    compileSdk = 37
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.coroutines)
    implementation(libs.serialization)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.okhttp.tls)
}

openApiGenerate {
    generatorName.set("kotlin")
    cleanupOutput.set(true)
    library.set("jvm-okhttp4")
    inputSpec.set(rootProject.file("../server/openapi/app.json").absolutePath)
    configFile.set(rootProject.file("../server/openapi/kotlin.json"))
    outputDir.set(layout.buildDirectory.dir("generated/openapi").get().asFile.absolutePath)
    packageName.set("me.rxresu.core.generated")
    apiPackage.set("me.rxresu.core.generated.api")
    modelPackage.set("me.rxresu.core.generated.model")
    invokerPackage.set("me.rxresu.core.generated.infrastructure")
    // Generator flattens this anyOf into mutually required branch fields. Preserve the union payload.
    schemaMappings.put("listApplications_200_response_inner_activity_inner", "kotlinx.serialization.json.JsonObject")
    // Untyped legacy styleRules values must retain JSON, rather than Kotlin Any without a serializer.
    typeMappings.put("AnyType", "JsonElement")
    importMappings.put("JsonElement", "kotlinx.serialization.json.JsonElement")
    // Imported letter documents contain numeric version constants; generator emits string-only enums.
    schemaMappings.put("importCoverLetter_request_document", "kotlinx.serialization.json.JsonObject")
    generateApiTests.set(false)
    generateModelTests.set(false)
    generateApiDocumentation.set(false)
    generateModelDocumentation.set(false)
}

tasks.configureEach {
    if (name.startsWith("compile") || name.startsWith("ksp")) dependsOn(tasks.named("openApiGenerate"))
}

androidComponents.onVariants { variant ->
    variant.sources.kotlin?.addStaticSourceDirectory(layout.buildDirectory.dir("generated/openapi/src/main/kotlin").get().asFile.absolutePath)
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }
