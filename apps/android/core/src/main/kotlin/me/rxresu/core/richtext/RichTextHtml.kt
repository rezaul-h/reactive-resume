package me.rxresu.core.richtext

import androidx.compose.ui.text.SpanStyle
import com.mohamedrejeb.richeditor.annotation.ExperimentalRichTextApi
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.model.RichSpanStyle
import com.mohamedrejeb.richeditor.model.RichTextConfig
import com.mohamedrejeb.richeditor.model.richSpanStyleDescriptor
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities

/** Per-field import. Never mount an editor for ReadOnly; display its reasons instead. */
sealed interface RichTextImport {
    val originalHtml: String

    data class ReadOnly(override val originalHtml: String, val reasons: List<String>) : RichTextImport

    class Editable internal constructor(
        override val originalHtml: String,
        val state: RichTextState,
        private val baseline: String,
    ) : RichTextImport {
        /** Call on a worker with a stable snapshot; UI owns state while mounted. */
        fun toHtml(): String = RichTextHtml.export(state.toHtml())

        /** Copy on the UI thread; serialize this detached model on a worker. */
        fun snapshotForSave(): Editable = Editable(originalHtml, state.copy().also(RichTextHtml::registerLiteralSpans), baseline)

        /** Loading/focus alone must never rewrite stored HTML. */
        fun htmlForSave(): String = toHtml().let { if (it == baseline) originalHtml else it }
    }
}

/**
 * Library owns editing and HTML conversion; jsoup owns HTML parsing.
 * Import on Dispatchers.Default before publishing state to Compose. Export a stable state
 * off-main; do not mutate a mounted RichTextState concurrently from a worker.
 */
@OptIn(ExperimentalRichTextApi::class)
object RichTextHtml {
    private val tags = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "strong", "b", "em", "i", "u", "s", "strike",
        "code", "a", "br", "ul", "ol", "li", "span", "mark",
    )
    private val textBlocks = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6")
    private val schemes = setOf("http", "https", "ftp", "ftps", "mailto", "tel", "callto", "sms", "cid", "xmpp")

    fun fromHtml(html: String): RichTextImport {
        val body = Jsoup.parseBodyFragment(html).body()
        val reasons = linkedSetOf<String>()
        body.getAllElements().filter { it !== body }.forEach { element ->
            val tag = element.normalName()
            if (tag !in tags) reasons += "Unsupported <$tag> formatting"
            element.attributes().forEach { attribute ->
                val allowed = when (attribute.key) {
                    "href" -> tag == "a"
                    "target" -> tag == "a" && attribute.value == "_blank"
                    "rel" -> tag == "a" && attribute.value.split(Regex("\\s+")).toSet() == setOf("noopener", "noreferrer", "nofollow")
                    "class" -> tag == "a" && attribute.value.isEmpty()
                    "start" -> tag == "ol"
                    "data-color" -> tag == "mark"
                    "data-resume-whitespace" -> tag in textBlocks && attribute.value == "preserve"
                    "style" -> true
                    else -> false
                }
                if (!allowed) reasons += "Unsupported ${attribute.key} on <$tag>"
            }
            if (tag == "a" && !safeLink(element.attr("href"))) reasons += "Unsupported link address"
            if (element.attr("style").split(';').any { it.isNotBlank() && ':' !in it }) {
                reasons += "Unsupported CSS declaration on <$tag>"
            }
            styles(element).keys.filter { it !in setOf("color", "background-color", "text-align") }.forEach {
                reasons += "Unsupported CSS $it on <$tag>"
            }
        }
        if (reasons.isNotEmpty()) return RichTextImport.ReadOnly(html, reasons.toList())
        val expected = normalize(html)
        val state = RichTextState()
        registerLiteralSpans(state)
        state.setHtml(encodeLiteralWhitespace(expected))
        val actual = normalize(decodeLiteralWhitespace(state.toHtml()))
        if (expected != actual) {
            // Library releases can regress a supported feature. No inferred success or silent loss.
            fun constructs(value: String): List<String> = Jsoup.parseBodyFragment(value).body().getAllElements()
                .drop(1).map { "<${it.normalName()}>" + if (it.hasAttr("style")) " style=${it.attr("style")}" else "" }
            val before = constructs(expected).groupingBy { it }.eachCount()
            val after = constructs(actual).groupingBy { it }.eachCount()
            val constructs = before.keys.filter { before[it] != after[it] }.joinToString(", ")
                .ifEmpty { "Whitespace or text preservation" }
            return RichTextImport.ReadOnly(html, listOf("HTML round-trip mismatch: $constructs"))
        }
        return RichTextImport.Editable(html, state, actual)
    }

    internal fun registerLiteralSpans(state: RichTextState) {
        state.spanStyleRegistry.register(richSpanStyleDescriptor<LiteralLF>("resume:lf", encode = { emptyMap() }, decode = { LiteralLF }))
        state.spanStyleRegistry.register(richSpanStyleDescriptor<LiteralCR>("resume:cr", encode = { emptyMap() }, decode = { LiteralCR }))
    }

    internal fun export(html: String): String {
        val decoded = decodeLiteralWhitespace(html)
        val body = Jsoup.parseBodyFragment(decoded).body()
        require(body.select("a").all { safeLink(it.attr("href")) }) { "Unsupported link address" }
        require(body.getAllElements().all { it === body || it.normalName() in tags }) { "Unsupported editor construct" }
        return normalize(decoded)
    }

    /** Canonical web-compatible serialization, not a sanitizer for rendering foreign HTML. */
    internal fun normalize(html: String): String {
        val body = Jsoup.parseBodyFragment(html).body()
        body.ownerDocument()!!.outputSettings().prettyPrint(false).escapeMode(Entities.EscapeMode.base)
        body.getAllElements().filter { it !== body }.toList().forEach { element ->
            if (element.attr("data-resume-whitespace") == "preserve") element.removeAttr("data-resume-whitespace")
            if (element.normalName() in textBlocks && literalWhitespace(literalText(element))) {
                element.attr("data-resume-whitespace", "preserve")
            }
            when (element.normalName()) {
                "b" -> element.tagName("strong")
                "i" -> element.tagName("em")
                "strike" -> element.tagName("s")
            }
            if (element.normalName() == "a") {
                element.removeAttr("target").removeAttr("rel").removeAttr("class")
                element.attr("target", "_blank").attr("rel", "noopener noreferrer nofollow")
            }
            if (element.normalName() == "ol" && element.attr("start") == "1") element.removeAttr("start")
            val css = styles(element).toMutableMap()
            if (element.normalName() == "mark") {
                css["background-color"] = element.attr("data-color").ifEmpty { css["background-color"] ?: "#ffff00" }
                element.removeAttr("data-color").tagName("span")
                if (css["color"] == "inherit") css.remove("color")
            }
            if (css.isNotEmpty()) {
                element.attr("style", css.toSortedMap().entries.joinToString("; ") { (key, value) ->
                    "$key: ${if (key.endsWith("color")) normalizeColor(value) else value}"
                })
            } else element.removeAttr("style")
            if (element.normalName() == "span" && element.attributes().isEmpty) element.unwrap()
        }
        // TipTap stores one <p> around list text; library serializes text directly in <li>.
        body.select("li").forEach { item ->
            val paragraphs = item.children().filter { it.normalName() == "p" }
            if (paragraphs.size == 1 && paragraphs[0].attributes().isEmpty) paragraphs[0].unwrap()
            // A list item is a paragraph in the library model. Keep the web marker on
            // a real <p>, not on <li>, and exclude nested list text from this decision.
            val inlineNodes = item.childNodes().takeWhile { it !is Element || it.normalName() !in setOf("ul", "ol") }
            val inlineText = inlineNodes.joinToString("") { if (it is org.jsoup.nodes.TextNode) it.wholeText else if (it is Element) literalText(it) else "" }
            if (paragraphs.isEmpty() && literalWhitespace(inlineText)) {
                val paragraph = Element("p").attr("data-resume-whitespace", "preserve")
                item.prependChild(paragraph)
                inlineNodes.forEach { paragraph.appendChild(it) }
            }
        }
        // Sort attributes independently of parser/library output order.
        body.getAllElements().forEach { element ->
            val attrs = element.attributes().asList().sortedBy { it.key }
            attrs.forEach { element.removeAttr(it.key) }
            attrs.forEach { element.attr(it.key, it.value) }
        }
        // Adjacent equal mark wrappers may have been merged by the editor. Canonicalize both sides.
        body.getAllElements().toList().asReversed().forEach { element ->
            var next = element.nextSibling()
            while (next is Element && element.normalName() in setOf("strong", "em", "u", "s", "code", "a", "span") &&
                next.normalName() == element.normalName() && next.attributes() == element.attributes()) {
                next.childNodes().toList().forEach { element.appendChild(it) }
                next.remove()
                next = element.nextSibling()
            }
        }
        body.children().filter { it.normalName() == "br" }.forEach { it.tagName("p") }
        return body.html().let { if (it == "<p></p>") "" else it }
    }

    private data object LiteralLF : RichSpanStyle {
        override fun getSpanStyle(config: RichTextConfig) = SpanStyle()
        override val acceptsNewTextAtEdges = false
    }

    private data object LiteralCR : RichSpanStyle {
        override fun getSpanStyle(config: RichTextConfig) = SpanStyle()
        override val acceptsNewTextAtEdges = false
    }

    private fun literalText(node: org.jsoup.nodes.Node): String = when (node) {
        is org.jsoup.nodes.TextNode -> node.wholeText
        is Element -> if (node.normalName() == "br") "\u2028" else node.childNodes().joinToString("") { literalText(it) }
        else -> ""
    }

    private fun decodeLiteralWhitespace(html: String): String {
        val body = Jsoup.parseBodyFragment(html).body()
        body.ownerDocument()!!.outputSettings().prettyPrint(false)
        body.select("span[data-richeditor-kind]").forEach { span ->
            val literal = when (span.attr("data-richeditor-kind")) { "resume:lf" -> "\n"; "resume:cr" -> "\r"; else -> return@forEach }
            fun restore(node: org.jsoup.nodes.Node) {
                if (node is org.jsoup.nodes.TextNode) node.text(node.wholeText.replace("\u2028", literal))
                node.childNodes().forEach { restore(it) }
            }
            restore(span)
            span.removeAttr("data-richeditor-kind").removeAttr("data-richeditor-attrs")
            if (span.attributes().isEmpty) span.unwrap()
        }
        return body.html()
    }

    private fun encodeLiteralWhitespace(html: String): String {
        val body = Jsoup.parseBodyFragment(html).body()
        body.ownerDocument()!!.outputSettings().prettyPrint(false)
        body.select("[data-resume-whitespace]").forEach { it.removeAttr("data-resume-whitespace") }
        body.select("li").forEach { item ->
            val paragraphs = item.children().filter { it.normalName() == "p" }
            if (paragraphs.size == 1 && paragraphs[0].attributes().isEmpty) paragraphs[0].unwrap()
        }
        fun encode(node: org.jsoup.nodes.Node): String = when (node) {
            is org.jsoup.nodes.TextNode -> Entities.escape(node.wholeText)
                .replace(" ", "&#32;").replace("\t", "&#9;")
                .replace("\r", "<span data-richeditor-kind=\"resume:cr\">&#8232;</span>")
                .replace("\n", "<span data-richeditor-kind=\"resume:lf\">&#8232;</span>")
            is Element -> {
                val children = node.childNodes().joinToString("") { encode(it) }
                if (node === body) children else {
                    val opening = "<${node.normalName()}${node.attributes().html()}>"
                    if (node.normalName() == "br") opening else opening + children + "</${node.normalName()}>"
                }
            }
            else -> node.outerHtml()
        }
        return encode(body)
    }

    private fun styles(element: Element): Map<String, String> = element.attr("style").split(';').mapNotNull {
        val parts = it.split(':', limit = 2)
        if (parts.size == 2) parts[0].trim().lowercase() to parts[1].trim() else null
    }.toMap()

    private fun safeLink(href: String): Boolean {
        if (href.isEmpty() || href.any { it.isWhitespace() || it.code < 32 || it.code == 127 || it in "\u200B\u200C\u200D\u2060\uFEFF" }) return false
        val scheme = Regex("^([a-z][a-z0-9+.-]*):", RegexOption.IGNORE_CASE).find(href)?.groupValues?.get(1)
        return scheme == null || scheme.lowercase() in schemes
    }

    private fun literalWhitespace(text: String): Boolean =
        text.contains('\n') || text.contains('\t') || text.contains('\r') || text.contains("  ") || text.startsWith(' ') || text.endsWith(' ') ||
            text.contains("\n ") || text.contains(" \n")

    private fun normalizeColor(value: String): String {
        val raw = value.lowercase().replace(Regex("rgba\\(([^()]+),\\s*1(?:\\.0+)?\\)"), "rgb($1)")
        if (raw.matches(Regex("#[0-9a-f]{3}"))) return "#" + raw.drop(1).map { "$it$it" }.joinToString("")
        val rgb = Regex("rgb\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*\\)").matchEntire(raw)
        return if (rgb != null) "#" + rgb.groupValues.drop(1).joinToString("") { it.toInt().toString(16).padStart(2, '0') } else raw
    }
}
