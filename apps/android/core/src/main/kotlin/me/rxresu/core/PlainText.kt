package me.rxresu.core

/**
 * Rich-text HTML as plain paragraphs, and back, for the plain-text editors (letter body, notes)
 * until the rich-text editor lands. Only HTML that survives the round trip unchanged is editable;
 * anything else (formatting, lists, links, extra spaces) is shown read-only so it is never lost.
 */
object PlainText {
    private val PARAGRAPH = Regex("<p>(.*?)</p>", RegexOption.DOT_MATCHES_ALL)
    private val BREAK = Regex("<br\\s*/?>")

    fun fromHtml(html: String): String =
        PARAGRAPH.findAll(html).joinToString("\n\n") { match ->
            match.groupValues[1]
                .replace(BREAK, "\n")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
        }

    fun toHtml(text: String): String =
        text
            .split(Regex("\n{2,}"))
            .filter { it.isNotBlank() }
            .joinToString("") { paragraph ->
                "<p>" +
                    paragraph
                        .trim()
                        .replace("&", "&amp;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                        .replace("\n", "<br>") +
                    "</p>"
            }

    /** True when the plain-text editor can edit [html] without losing anything. */
    fun editable(html: String): Boolean = html.isBlank() || toHtml(fromHtml(html)) == html
}
