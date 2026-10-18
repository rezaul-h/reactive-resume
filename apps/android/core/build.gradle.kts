import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import javax.inject.Inject
import org.gradle.process.ExecOperations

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
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.material3)
    api(libs.rich.editor)
    implementation(libs.jsoup)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.coroutines)
    implementation(libs.serialization)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.okhttp.tls)
}

// Kotlin serialization enums only encode strings. Keep primitive constants primitive in the
// build-only projection; server validation remains authoritative for their allowed values.
val nativeGeneratorSpec = layout.buildDirectory.file("generated/settings-app.json")
val prepareNativeGeneratorSpec by tasks.registering {
    inputs.file(rootProject.file("../server/openapi/app.json"))
    outputs.file(nativeGeneratorSpec)
    doLast {
        val document = JsonSlurper().parse(rootProject.file("../server/openapi/app.json"))
        fun normalize(value: Any?) {
            when (value) {
                is MutableMap<*, *> -> {
                    @Suppress("UNCHECKED_CAST") val schema = value as MutableMap<String, Any?>
                    // X-Client belongs to shared HTTP transport, not every generated method's
                    // positional arguments (which otherwise breaks optional body call sites).
                    val parameters = schema["parameters"] as? MutableList<*>
                    parameters?.removeAll { (it as? Map<*, *>)?.get("name") == "X-Client" }
                    val enum = schema["enum"] as? List<*>
                    if (enum != null && enum.any { it != null && it !is String }) {
                        schema.remove("enum")
                        if (schema["type"] == null)
                            schema["type"] = if (enum.any { it is Boolean }) "boolean" else "number"
                    }
                    schema.values.toList().forEach(::normalize)
                }
                is List<*> -> value.forEach(::normalize)
            }
        }
        normalize(document)
        // Keep PATCH presence models distinct from deduplicated legacy PUT body classes.
        ((document as Map<*, *>)["paths"] as Map<*, *>).values.forEach { path ->
            val patch = (path as? Map<*, *>)?.get("patch") as? Map<*, *> ?: return@forEach
            val body = patch["requestBody"] as? Map<*, *> ?: return@forEach
            val content = body["content"] as? Map<*, *> ?: return@forEach
            val media = content["application/json"] as? Map<*, *> ?: return@forEach
            @Suppress("UNCHECKED_CAST")
            val schema = media["schema"] as? MutableMap<String, Any?> ?: return@forEach
            schema["title"] = "${patch["operationId"]}_request"
        }
        nativeGeneratorSpec.get().asFile.apply {
            parentFile.mkdirs()
            writeText(JsonOutput.toJson(document))
        }
    }
}

tasks.named("openApiGenerate") { dependsOn(prepareNativeGeneratorSpec) }

openApiGenerate {
    generatorName.set("kotlin")
    cleanupOutput.set(true)
    library.set("jvm-okhttp4")
    inputSpec.set(nativeGeneratorSpec.get().asFile.absolutePath)
    configFile.set(rootProject.file("../server/openapi/kotlin.json"))
    outputDir.set(layout.buildDirectory.dir("generated/openapi").get().asFile.absolutePath)
    packageName.set("me.rxresu.core.generated")
    apiPackage.set("me.rxresu.core.generated.api")
    modelPackage.set("me.rxresu.core.generated.model")
    invokerPackage.set("me.rxresu.core.generated.infrastructure")
    // Generator flattens this anyOf into mutually required branch fields. Preserve the union
    // payload.
    schemaMappings.put(
        "listApplications_200_response_inner_activity_inner",
        "kotlinx.serialization.json.JsonObject",
    )
    // Untyped legacy styleRules values must retain JSON, rather than Kotlin Any without a
    // serializer.
    typeMappings.put("AnyType", "JsonElement")
    importMappings.put("JsonElement", "kotlinx.serialization.json.JsonElement")
    // Imported letter documents contain numeric version constants; generator emits string-only
    // enums.
    schemaMappings.put(
        "importCoverLetter_request_document",
        "kotlinx.serialization.json.JsonObject",
    )
    // A nullable Kotlin default cannot distinguish an absent PATCH field from explicit null.
    // Preserve presence for every partial-update body with optional nullable properties via
    // JsonObject.
    val source = JsonSlurper().parse(rootProject.file("../server/openapi/app.json")) as Map<*, *>
    (source["paths"] as Map<*, *>).values.forEach { path ->
        val patch = (path as? Map<*, *>)?.get("patch") as? Map<*, *> ?: return@forEach
        val request = patch["requestBody"] as? Map<*, *> ?: return@forEach
        val content = request["content"] as? Map<*, *> ?: return@forEach
        val media = content["application/json"] as? Map<*, *> ?: return@forEach
        val schema = media["schema"] as? Map<*, *> ?: return@forEach
        val required = schema["required"] as? List<*> ?: emptyList<Any>()
        val properties = schema["properties"] as? Map<*, *> ?: return@forEach
        if (
            properties.any { (key, value) ->
                key !in required && (value as? Map<*, *>)?.get("nullable") == true
            }
        ) {
            schemaMappings.put(
                "${patch["operationId"]}_request",
                "kotlinx.serialization.json.JsonObject",
            )
        }
    }
    generateApiTests.set(false)
    generateModelTests.set(false)
    generateApiDocumentation.set(false)
    generateModelDocumentation.set(false)
}

tasks.configureEach {
    if (name.startsWith("compile") || name.startsWith("ksp"))
        dependsOn(tasks.named("openApiGenerate"))
}

androidComponents.onVariants { variant ->
    variant.sources.kotlin?.addStaticSourceDirectory(
        layout.buildDirectory.dir("generated/openapi/src/main/kotlin").get().asFile.absolutePath
    )
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

/**
 * Builds libnative_core.so for arm64-v8a, armeabi-v7a and x86_64 through packages/native-core
 * (core.js, then cargo-ndk) and packages it. Gradle skips it while its inputs and output are
 * unchanged. Needs the workspace installed (pnpm install), Rust with cargo-ndk, and NDK 28.2.
 */
abstract class BuildNativeCore : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal abstract val repository: DirectoryProperty

    @get:OutputDirectory abstract val jniLibs: DirectoryProperty

    @get:Inject abstract val exec: ExecOperations

    @get:Inject abstract val files: FileSystemOperations

    @TaskAction
    fun build() {
        exec.exec {
            workingDir = repository.get().asFile
            commandLine(
                "bash",
                "-c",
                "pnpm --filter @reactive-resume/native-core build && bash packages/native-core/rust/build.sh android",
            )
        }
        files.sync {
            from(repository.dir("packages/native-core/dist/android"))
            into(jniLibs)
        }
    }
}

val workspace = rootProject.layout.projectDirectory.dir("../..")
val buildNativeCore =
    tasks.register<BuildNativeCore>("buildNativeCore") {
        repository.set(workspace)
        jniLibs.set(layout.buildDirectory.dir("nativeCore/jniLibs"))
        // core.js bundles these workspace packages; the crate embeds core.js.
        sources.from(
            listOf("native-core", "pdf", "schema", "resume", "utils", "fonts", "docx", "odt").map {
                workspace.dir("packages/$it").asFileTree.matching {
                    exclude("**/node_modules/**", "**/dist/**", "**/target/**", "**/*.test.*")
                }
            } + workspace.file("pnpm-lock.yaml") // pinned npm packages core.js bundles (pdf.js)
        )
    }

// The native core's third-party notices (Rust crates and core.js packages), for the Licences screen.
abstract class NativeCoreNotices : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notices: RegularFileProperty

    @get:OutputDirectory abstract val assets: DirectoryProperty

    @get:Inject abstract val files: FileSystemOperations

    @TaskAction
    fun copy() {
        files.sync {
            from(notices)
            into(assets)
        }
    }
}

val nativeCoreNotices =
    tasks.register<NativeCoreNotices>("nativeCoreNotices") {
        notices.set(workspace.file("packages/native-core/THIRD_PARTY_NOTICES.md"))
    }

androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildNativeCore, BuildNativeCore::jniLibs)
    variant.sources.assets?.addGeneratedSourceDirectory(nativeCoreNotices, NativeCoreNotices::assets)
}
