package me.rxresu.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rxresu.core.generated.api.DocumentsApi
import me.rxresu.core.generated.api.ResumesApi
import me.rxresu.core.generated.model.CreateResumeRequest
import me.rxresu.core.generated.model.TrashDocumentRequest
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicitly opt in on a disposable localhost account. Never run against production. */
class LiveContractTest {
    @Test
    fun documentsConflictGateAndNativeRender() = runBlocking {
        val origin = System.getenv("RR_LIVE_SERVER")
        assumeTrue("Set RR_LIVE_SERVER and RR_LIVE_API_KEY for live contracts", origin != null)
        require(java.net.URI(origin).host in setOf("localhost", "127.0.0.1"))
        val key = requireNotNull(System.getenv("RR_LIVE_API_KEY"))
        val previousBuild = AppCompatibility.build
        val previousVersion = AppCompatibility.version
        AppCompatibility.version = "1.0.0"
        AppCompatibility.build = Int.MAX_VALUE
        try {
            val storage =
                object : AuthStorage {
                    private val values = mutableMapOf<String, String>()

                    override suspend fun get(name: String) = values[name]

                    override suspend fun put(name: String, value: String?) {
                        if (value == null) values.remove(name) else values[name] = value
                    }
                }
            val auth = AuthRepository(storage)
            auth.signInForLocalTest(origin!!, key)
            val owner = requireNotNull(auth.session.value)
            val http = apiHttpClient(auth, owner)
            val base = "$origin/api/openapi"
            val resumes = ResumesApi(base, http)
            val documents = DocumentsApi(base, http)
            val remote = ResumeRemote(resumes, RawApi(http, base))
            val id =
                resumes.createResume(
                    CreateResumeRequest("LIVE1 JVM", emptyList(), withSampleData = false)
                )
            val removal = TrashDocumentRequest(TrashDocumentRequest.Type.RESUME, id)
            try {
                assertTrue(documents.listDocuments().any { it.id == id })
                assertEquals(id, resumes.getResume(id).id)
                val baseline = remote.read(id)
                val edited =
                    baseline
                        .with(listOf("data", "basics", "name"), JsonPrimitive("LIVE1 JVM Updated"))
                        .jsonObject
                remote.save(edited, baseline, "live1-jvm", false)
                try {
                    remote.save(edited, baseline, "live1-jvm", false)
                    fail("Stale write unexpectedly succeeded")
                } catch (error: ApiError.Server) {
                    assertEquals(409, error.status)
                    assertEquals("RESUME_VERSION_CONFLICT", error.code)
                    assertTrue(remote.isConflict(error))
                }
                val fetched = remote.read(id)
                assertEquals(
                    "LIVE1 JVM Updated",
                    fetched["data"]!!
                        .jsonObject["basics"]!!
                        .jsonObject["name"]!!
                        .jsonPrimitive
                        .content,
                )
                renderOnHost(fetched)
                AppCompatibility.build = 1
                try {
                    documents.listDocuments()
                    fail("Build 1 must be rejected (server minimum must exceed 1)")
                } catch (error: ApiError.Server) {
                    assertEquals(426, error.status)
                    assertEquals("APP_UPDATE_REQUIRED", error.code)
                    assertTrue(
                        AppCompatibility.blocked(1, AppCompatibility.answers.value[origin]?.minimum)
                    )
                } finally {
                    AppCompatibility.build = Int.MAX_VALUE
                }
                println(
                    "LIVE1 JVM: documents, create/read/update, stale conflict, 426 gate, C-ABI render passed"
                )
            } finally {
                documents.trashDocument(removal)
                documents.purgeDocument(removal)
            }
        } finally {
            AppCompatibility.build = previousBuild
            AppCompatibility.version = previousVersion
        }
    }

    private fun renderOnHost(document: JsonObject) {
        var root = File(System.getProperty("user.dir")).absoluteFile
        while (!File(root, "tests/native/render-live-resume.py").isFile) {
            root = requireNotNull(root.parentFile) { "Repository root not found" }
        }
        val input = Files.createTempFile("rr-live-jvm-", ".json").toFile()
        try {
            input.writeText(document.toString())
            val process =
                ProcessBuilder(
                        "python3",
                        File(root, "tests/native/render-live-resume.py").path,
                        input.path,
                    )
                    .redirectErrorStream(true)
                    .start()
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                fail("Native render timed out")
            }
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.exitValue())
            println(output.trim())
        } finally {
            input.delete()
        }
    }
}
