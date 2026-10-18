package me.rxresu.core

import org.junit.Assert.*
import org.junit.Test

class ThirdPartyNoticesTest {
    /** A `##` line inside a licence text (swift-collections, Rust crates) is not a heading. */
    @Test
    fun splitsAtHeadingsOutsideLicenceTexts() {
        val notices =
            ThirdPartyNotice.parse(
                """
                # Third-party notices
                Intro.
                ## rquickjs 0.14.0
                Licence: MIT.
                ### LICENSE
                ```text
                ## Not a heading ##
                ```
                ## zod 4.6.7
                Licence: MIT.
                """
                    .trimIndent()
            )
        assertEquals(listOf("rquickjs 0.14.0", "zod 4.6.7"), notices.map { it.title })
        assertEquals(listOf("MIT", "MIT"), notices.map { it.licence })
        assertTrue(notices[0].text.contains("Not a heading"))
    }
}
