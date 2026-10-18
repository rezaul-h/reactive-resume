package me.rxresu.core.agent

import kotlin.random.Random
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentStreamTest {
    private val fixture = javaClass.classLoader!!.getResource("agent/reply.sse")!!.readText()

    private fun parse(text: String, random: Random): List<AgentEvent> {
        val events = mutableListOf<AgentEvent>()
        val parser = AgentStreamParser { events += it }
        var index = 0
        while (index < text.length) {
            val size = random.nextInt(1, 9)
            parser.feed(text.substring(index, minOf(text.length, index + size)))
            index += size
        }
        return events
    }

    @Test
    fun `both framing layers survive any chunk boundary and build the reply`() {
        repeat(20) { seed ->
            val events = parse(fixture, Random(seed))
            assertEquals(AgentEvent.Done, events.last())
            val builder = UiMessageBuilder()
            events.filterIsInstance<AgentEvent.Chunk>().forEach { builder.apply(it.value) }
            val message = builder.message()
            assertEquals("msg-1", message["id"]!!.jsonPrimitive.content)
            val parts = message["parts"]!!.jsonArray.map { it.jsonObject }
            val types = parts.map { it["type"]!!.jsonPrimitive.content }
            assertEquals(
                listOf(
                    "step-start",
                    "reasoning",
                    "text",
                    "tool-propose_edits",
                    "source-url",
                    "data-notice",
                    "step-start",
                    "tool-ask_user_question",
                ),
                types,
            )
            assertEquals("Hello wörld — ✓", parts[2]["text"]!!.jsonPrimitive.content)
            assertEquals("done", parts[2]["state"]!!.jsonPrimitive.content)
            assertEquals("output-available", parts[3]["state"]!!.jsonPrimitive.content)
            assertEquals(
                "e1",
                parts[3]["output"]!!
                    .jsonObject["edits"]!!
                    .jsonArray[0]
                    .jsonObject["id"]!!
                    .jsonPrimitive
                    .content,
            )
            // A data part with the same id replaces the earlier one.
            assertEquals(2, parts[5]["data"]!!.jsonObject["v"]!!.jsonPrimitive.int)
            assertEquals("input-available", parts[7]["state"]!!.jsonPrimitive.content)
            assertEquals("tool-calls", builder.finishReason)
            assertEquals(
                3,
                message["metadata"]!!.jsonObject["usage"]!!.jsonObject["tokens"]!!.jsonPrimitive.int,
            )

            // The question is unanswered, so the reply doesn't continue yet; answering completes
            // it.
            assertFalse(lastAssistantMessageIsCompleteWithToolCalls(listOf(message)))
            assertTrue(builder.answer("call-2", JsonPrimitive("A")))
            assertTrue(lastAssistantMessageIsCompleteWithToolCalls(listOf(builder.message())))
        }
    }

    @Test
    fun `an outer error event ends the stream with its envelope`() {
        val events =
            parse(
                "event: message\ndata: \"data: {\\\"type\\\":\\\"start\\\"}\\n\\n\"\n\n" +
                    "event: error\ndata: {\"code\":\"RATE_LIMITED\",\"message\":\"Slow down\"}\n\n" +
                    "event: message\ndata: \"data: {\\\"type\\\":\\\"text-start\\\",\\\"id\\\":\\\"t\\\"}\\n\\n\"\n\n",
                Random(1),
            )
        assertEquals(2, events.size)
        assertEquals(AgentEvent.Failed("RATE_LIMITED", "Slow down"), events[1])
    }
}
