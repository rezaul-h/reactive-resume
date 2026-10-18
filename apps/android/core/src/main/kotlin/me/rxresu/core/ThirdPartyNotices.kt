package me.rxresu.core

/**
 * One component from packages/native-core/THIRD_PARTY_NOTICES.md: its `## name version` heading,
 * the declared licence and everything under the heading.
 */
data class ThirdPartyNotice(val title: String, val licence: String, val text: String) {
    companion object {
        /**
         * Splits a notices file at its `##` headings, skipping headings inside fenced licence
         * texts.
         */
        fun parse(markdown: String): List<ThirdPartyNotice> {
            val notices = mutableListOf<ThirdPartyNotice>()
            var title: String? = null
            val body = mutableListOf<String>()
            var fenced = false
            fun flush() {
                val heading = title ?: return
                val licence =
                    body
                        .firstOrNull { it.startsWith("Licence: ") }
                        ?.removePrefix("Licence: ")
                        ?.removeSuffix(".")
                val text =
                    body
                        .filterNot { it.startsWith("Licence: ") || it.startsWith("```") }
                        .joinToString("\n")
                        .trim()
                notices += ThirdPartyNotice(heading, licence.orEmpty(), text)
            }
            for (line in markdown.lines()) {
                if (line.startsWith("```")) fenced = !fenced
                if (!fenced && line.startsWith("## ")) {
                    flush()
                    title = line.removePrefix("## ")
                    body.clear()
                } else if (title != null) body += line
            }
            flush()
            return notices
        }
    }
}
