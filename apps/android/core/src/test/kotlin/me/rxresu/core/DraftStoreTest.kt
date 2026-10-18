package me.rxresu.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DraftStoreTest {
    private fun resume(name: String, updatedAt: String = "2026-10-18T10:00:00Z") = buildJsonObject {
        put("id", "r1")
        put("name", "Resume")
        put("isLocked", false)
        put("updatedAt", updatedAt)
        putJsonObject("data") { putJsonObject("basics") { put("name", name) } }
    }

    private class FakeRemote(var server: JsonObject) : DraftRemote("resume", 500) {
        val saves = mutableListOf<JsonObject>()
        var failWith: Exception? = null

        override suspend fun read(id: String) = server

        override suspend fun save(
            document: JsonObject,
            baseline: JsonObject,
            sessionId: String,
        ): JsonObject {
            failWith?.let { throw it }
            // The server's version check.
            if (baseline.text("updatedAt") != server.text("updatedAt"))
                throw ApiError.Server(true, "RESUME_VERSION_CONFLICT", 409, "stale")
            saves += document
            server =
                JsonObject(
                    document + ("updatedAt" to JsonPrimitive("2026-10-18T11:0${saves.size}:00Z"))
                )
            return server
        }

        override suspend fun copy(
            document: JsonObject,
            copyId: String?,
            remember: suspend (String) -> Unit,
        ) = remember("copy")

        override fun version(document: JsonObject) =
            java.time.OffsetDateTime.parse(document.text("updatedAt")).toInstant().toEpochMilli()

        override fun data(document: JsonObject): JsonElement = document.getValue("data")

        override fun fields(data: JsonElement) = mapOf("data" to data)

        override fun isConflict(error: Throwable) =
            error is ApiError.Server && error.code == "RESUME_VERSION_CONFLICT"
    }

    private val disk = mutableMapOf<String, DraftRecord>()
    // Suspends like Room does, so a cancelled caller fails here as it would on a device.
    private val persistence =
        DraftPersistence(
            {
                yield()
                disk[it]
            },
        ) { key, record ->
            yield()
            disk[key] = record
        }

    private fun TestScope.store(remote: FakeRemote, online: Boolean = true) =
        DraftStore(
            remote,
            persistence,
            { online },
            this,
            { testScheduler.currentTime },
            { "session" },
        )

    private fun rename(name: String): (JsonElement) -> JsonElement = {
        buildJsonObject { putJsonObject("basics") { put("name", name) } }
    }

    @Test
    fun debouncesTypingIntoOneSaveOfTheLatestData() = runTest {
        val remote = FakeRemote(resume("A"))
        val store = store(remote)
        store.open("r1")
        store.update("basics.name", edit = rename("Ad"))
        advanceTimeBy(300)
        store.update("basics.name", edit = rename("Ada"))
        advanceTimeBy(499)
        runCurrent()
        assertTrue(remote.saves.isEmpty())
        assertEquals(SaveStatus.Saving, store.state.value.status)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, remote.saves.size)
        assertEquals(
            "Ada",
            remote.saves
                .single()["data"]!!
                .jsonObject["basics"]!!
                .jsonObject["name"]!!
                .jsonPrimitive
                .content,
        )
        assertEquals(SaveStatus.Saved, store.state.value.status)
        assertEquals(remote.server, disk.getValue("resume:r1").baseline)
    }

    @Test
    fun anOpenedDocumentOpensOfflineAfterARestart() = runTest {
        val remote = FakeRemote(resume("A"))
        store(remote).open("r1")

        // Restart offline: a new store reads only this device's copy.
        val offline = store(remote, online = false)
        offline.open("r1")
        assertEquals(resume("A"), offline.state.value.document)
        assertFalse(offline.state.value.loadError)
        assertFalse(offline.state.value.restored)
        offline.update("name", edit = rename("Offline"))
        advanceTimeBy(600)
        runCurrent()
        assertTrue(offline.pending)

        // Back online, the edit is still queued and is sent.
        val online = store(remote)
        online.open("r1")
        runCurrent()
        assertEquals("Offline", remote.server["data"]!!.jsonObject["basics"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        // A clean copy that went stale elsewhere is replaced, not raised as a conflict.
        remote.server = resume("Elsewhere", "2026-10-18T14:00:00Z")
        val later = store(remote)
        later.open("r1")
        assertNull(later.state.value.conflict)
        assertEquals(remote.server, later.state.value.document)
    }

    @Test
    fun coalescesSameFieldEditsWithinOneSecondIntoOneUndoStep() = runTest {
        val store = store(FakeRemote(resume("A")))
        store.open("r1")
        store.update("name", edit = rename("Ad"))
        advanceTimeBy(900)
        store.update("name", edit = rename("Ada"))
        advanceTimeBy(1100)
        store.update("name", edit = rename("Ada L"))
        store.update("headline", edit = rename("Ada Lo"))
        store.undo()
        store.undo()
        store.undo()
        assertEquals(
            "A",
            store.state.value.document!!["data"]!!
                .jsonObject["basics"]!!
                .jsonObject["name"]!!
                .jsonPrimitive
                .content,
        )
        assertFalse(store.state.value.canUndo)
        assertTrue(store.state.value.canRedo)
        assertTrue(shouldCoalesce(0, null, true, 499, null, false))
        assertFalse(shouldCoalesce(0, null, true, 500, null, false))
        assertFalse(shouldCoalesce(0, "a", true, 10, "a", newStep = true))
    }

    @Test
    fun offlineEditsStayOnDeviceAndConflictsAskForAChoice() = runTest {
        val remote = FakeRemote(resume("A"))
        var online = true
        val store =
            DraftStore(
                remote,
                persistence,
                { online },
                this,
                { testScheduler.currentTime },
                { "session" },
            )
        var pending = 0
        store.onPending = { pending++ }
        store.open("r1")
        online = false
        store.update("name", edit = rename("Mine"))
        advanceTimeBy(600)
        runCurrent()
        assertEquals(SaveStatus.Offline, store.state.value.status)
        assertTrue(pending > 0)
        assertNotNull(disk["resume:r1"])

        // Someone else saved meanwhile: the save is rejected as a version conflict.
        remote.server = resume("Theirs", "2026-10-18T12:00:00Z")
        remote.failWith = ApiError.Server(true, "RESUME_VERSION_CONFLICT", 409, "stale")
        online = true
        store.flush()
        assertEquals(
            "Theirs",
            store.state.value.conflict!!["data"]!!
                .jsonObject["basics"]!!
                .jsonObject["name"]!!
                .jsonPrimitive
                .content,
        )

        remote.failWith = null
        store.resolve(ConflictChoice.KeepMine)
        runCurrent()
        assertNull(store.state.value.conflict)
        assertEquals(
            "Mine",
            remote.server["data"]!!
                .jsonObject["basics"]!!
                .jsonObject["name"]!!
                .jsonPrimitive
                .content,
        )
        assertEquals(SaveStatus.Saved, store.state.value.status)
    }

    @Test
    fun keepMineStillCatchesALaterEditFromElsewhere() = runTest {
        val remote = FakeRemote(resume("A"))
        var online = true
        val store =
            DraftStore(
                remote,
                persistence,
                { online },
                this,
                { testScheduler.currentTime },
                { "session" },
            )
        store.open("r1")
        store.update("name", edit = rename("Mine"))
        remote.server = resume("Theirs", "2026-10-18T12:00:00Z")
        store.flush()
        assertNotNull(store.state.value.conflict)

        // Keep mine while offline: the save waits on the device.
        online = false
        store.resolve(ConflictChoice.KeepMine)
        runCurrent()
        // Another device saves before this one reconnects.
        remote.server = resume("Newer", "2026-10-18T13:00:00Z")
        online = true
        store.flush()
        assertNotNull(store.state.value.conflict)
        assertEquals(
            "Newer",
            remote.server["data"]!!
                .jsonObject["basics"]!!
                .jsonObject["name"]!!
                .jsonPrimitive
                .content,
        )
    }

    @Test
    fun classifiesConflictsPerDocumentType() {
        val stale = ApiError.Server(true, "RESUME_VERSION_CONFLICT", 409, "stale")
        val letterStale = ApiError.Server(true, "CONFLICT", 409, "stale")
        val resumes =
            ResumeRemote(
                me.rxresu.core.generated.api.ResumesApi("http://localhost"),
                RawApi(okhttp3.OkHttpClient(), "http://localhost"),
            )
        val letters =
            LetterRemote(
                me.rxresu.core.generated.api.CoverLettersApi("http://localhost"),
                RawApi(okhttp3.OkHttpClient(), "http://localhost"),
            )
        assertTrue(resumes.isConflict(stale))
        assertFalse(resumes.isConflict(letterStale))
        assertTrue(letters.isConflict(letterStale))
        assertFalse(letters.isConflict(stale))
        assertFalse(letters.isConflict(ApiError.Offline()))
        assertTrue(DraftStore.isLocked(ApiError.Server(true, "RESUME_LOCKED", 403, "locked")))
    }
}
