package me.rxresu.core.agent

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.*
import me.rxresu.core.Account
import me.rxresu.core.Session
import me.rxresu.core.Tokens
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentComposerTest {
    private fun session(origin: String, id: String) = Session(origin, Account(id, id), Tokens("", null, 0))
    private fun attachment(id: String, message: String? = null) = buildJsonObject {
        put("id", id); put("filename", "notes.txt"); put("mediaType", "text/plain")
        put("messageId", message?.let(::JsonPrimitive) ?: JsonNull)
    }
    private fun message(id: String) = buildJsonObject { put("id", id); put("role", "user") }

    @Test fun restoresScopedDraftAndClearsOnlyAuthoritativeAcknowledgment() = runTest {
        val disk = mutableMapOf<Pair<String, String>, String>()
        fun store(owner: Session, thread: String): AgentComposerStore {
            val key = owner.storageKey to thread
            return AgentComposerStore(this, { disk[key]?.let { Json.decodeFromString<AgentComposerDraft>(it) } },
                { disk[key] = Json.encodeToString(it) })
        }
        val owner = session("https://one.test", "alice")
        val composer = store(owner, "thread-one")
        runCurrent()
        composer.update { it.copy(text = "Draft 🧑🏽‍💻", attachments = listOf(ChatAttachment("file-one", "notes.txt", "text/plain"))) }.join()
        for ((account, thread) in listOf(owner to "thread-two", session("https://two.test", "alice") to "thread-one",
            session("https://one.test", "bob") to "thread-one")) {
            val other = store(account, thread)
            runCurrent()
            assertEquals(AgentComposerDraft(), other.state.value)
        }
        val restored = store(owner, "thread-one")
        runCurrent()
        assertEquals(composer.state.value, restored.state.value)
        restored.prepareSend("new-message", restored.state.value.text)
        restored.update { it.acknowledged(listOf(message("old-message")), listOf(attachment("file-one")), it.attachments) }.join()
        assertEquals("Draft 🧑🏽‍💻", restored.state.value.text)
        restored.update { it.copy(text = "Next question") }.join()
        restored.update { it.acknowledged(listOf(message("new-message")), listOf(attachment("file-one", "database-message")), it.attachments) }.join()
        assertEquals("Next question", restored.state.value.text)
        assertTrue(restored.state.value.attachments.isEmpty())
        restored.prepareSend("second-message", restored.state.value.text)
        val killed = store(owner, "thread-one")
        runCurrent()
        killed.update { it.acknowledged(listOf(message("second-message")), emptyList(), emptyList()) }.join()
        val cleared = store(owner, "thread-one")
        runCurrent()
        assertEquals(AgentComposerDraft(), cleared.state.value)
    }

    @Test fun failedPersistenceKeepsDraftAndRefreshMergesConcurrentAttachmentChanges() = runTest {
        val composer = AgentComposerStore(this, { null }, { throw java.io.IOException("disk full") })
        runCurrent()
        composer.update { it.copy(text = "Keep this") }.join()
        assertEquals("Keep this", composer.state.value.text)
        assertNotNull(composer.error.value)
        val removed = ChatAttachment("removed", "notes.txt", "text/plain")
        val newer = ChatAttachment("newer", "notes.txt", "text/plain")
        val merged = AgentComposerDraft(attachments = listOf(newer)).acknowledged(emptyList(),
            listOf(attachment("removed"), attachment("recovered")), listOf(removed))
        assertEquals(listOf("recovered", "newer"), merged.attachments.map { it.id })
    }

    @Test fun utf16ContractFixturesMatchJavaScriptAndSwift() {
        val fixtures = listOf("hello" to 5, "😀" to 2, "e\u0301" to 2, "🧑🏽‍💻" to 7, "🇩🇪" to 4)
        for ((value, expected) in fixtures) assertEquals(expected, value.length)
        assertTrue("😀".repeat(3).length in 6..64)
        assertFalse("😀".repeat(33).length in 6..64)
    }
}
