package me.rxresu.core

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

class ReflowTest {
    @Test
    fun followsTreeOrderAndWebEntryShapes() {
        val data =
            Json.parseToJsonElement(
                    """
                {"summary":{"content":"<p>Hi</p>"},
                 "basics":{"email":"a@b.c","phone":"+1 555 0100","website":{"url":"https://x.dev","label":""},
                   "customFields":[{"text":"Blog","link":"javascript:alert(1)"}]},
                 "sections":{"experience":{"items":[
                   {"id":"e1","company":"Acme","position":"Lead","period":"2020","location":"Oslo",
                    "website":{"url":"ftp://no","label":""},"roles":[{"position":"Lead","period":"2021"}]},
                   {"id":"e2","company":"Hidden","hidden":true}]}},
                 "customSections":[{"id":"c1","type":"skills","items":[{"id":"s1","name":"Kotlin","keywords":["a","b"]}]}]}
                """
                )
                .jsonObject
        val tree =
            Json.parseToJsonElement(
                """{"kind":"page","children":[{"kind":"section","id":"c1","children":[{"kind":"item","id":"s1","children":[]}]},
                   {"kind":"region","children":[{"kind":"section","id":"experience","children":[{"kind":"list","children":[{"kind":"item","id":"e1","children":[]}]}]}]},
                   {"kind":"section","id":"summary","children":[]}]}"""
            )
        val blocks = Reflow.blocks(data, Reflow.collect(tree))
        assertEquals(listOf("c1", "experience", "summary"), blocks.map { it.sectionId })
        assertEquals("Kotlin", blocks[0].entries.single().title)
        assertEquals("a, b", blocks[0].entries.single().keywords)
        // A role repeating the position leads with the company; unsafe link dropped.
        val job = blocks[1].entries.single()
        assertEquals("Acme", job.title)
        assertEquals("2020 · Oslo", job.detail)
        assertEquals(null, job.link)
        assertEquals("<p>Hi</p>", blocks[2].entries.single().html)
        assertEquals(
            listOf("mailto:a@b.c", "tel:+15550100", "https://x.dev", null),
            Reflow.contacts(data["basics"]).map { it.href },
        )
    }
}
