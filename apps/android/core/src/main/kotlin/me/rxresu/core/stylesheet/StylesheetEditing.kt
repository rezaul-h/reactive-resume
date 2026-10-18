package me.rxresu.core.stylesheet

/** Explicit menus on stock text fields. Compiler remains validation authority. */
object StylesheetEditing {
    fun completionStart(text: String, offset: Int): Int {
        var start = offset.coerceIn(0, text.length)
        while (start > 0 && text[start - 1] in "-_@#abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789") start--
        return start
    }

    fun completions(text: String, offset: Int): List<String> {
        val before = text.take(offset)
        val prefix = before.substring(completionStart(text, offset))
        val open = before.lastIndexOf('{')
        val labels = when {
            prefix.startsWith("--resume-") -> StylesheetCatalog.variables
            prefix.startsWith('@') -> listOf("@media")
            open > before.lastIndexOf('}') -> {
                val declaration = before.substring(maxOf(open, before.lastIndexOf(';')) + 1)
                if (':' in declaration) (StylesheetCatalog.properties[declaration.substringBefore(':').trim()] ?: emptyList()) +
                    StylesheetCatalog.variables.map { "var($it)" }
                else StylesheetCatalog.properties.keys.sorted().map { "$it: " }
            }
            else -> StylesheetCatalog.selectors
        }
        return labels.filter { it.startsWith(prefix) }
    }

    fun selector(kind: String, id: String): String {
        val value = buildString {
            id.forEach { c -> append(when {
                c.code == 0 -> "\uFFFD"
                c.code in 1..31 || c.code == 127 -> "\\${c.code.toString(16)} "
                c == '"' -> "\\\""
                c == '\\' -> "\\\\"
                else -> c.toString()
            }) }
        }
        return "$kind[id=\"$value\"]"
    }

    /** Changes whitespace only, never rebuilds declarations or drops comments. */
    fun format(source: String): String? {
        val out = StringBuilder()
        var quote: Char? = null
        var comment = false
        var escaped = false
        var depth = 0
        var parens = 0
        var brackets = 0
        var indent = false
        var index = 0
        while (index < source.length) {
            val c = source[index]
            val next = source.getOrNull(index + 1)
            when {
                comment -> {
                    out.append(c)
                    if (c == '*' && next == '/') { out.append('/'); index++; comment = false }
                }
                escaped -> { out.append(c); escaped = false }
                c == '\\' -> { out.append(c); escaped = true }
                quote != null -> { out.append(c); if (c == quote) quote = null }
                else -> {
                    if (indent && c.isWhitespace()) { index++; continue }
                    if (indent) { out.append("\t".repeat(maxOf(0, depth - if (c == '}') 1 else 0))); indent = false }
                    when {
                        c == '"' || c == '\'' -> { quote = c; out.append(c) }
                        c == '/' && next == '*' -> { comment = true; out.append("/*"); index++ }
                        c == '(' -> { parens++; out.append(c) }
                        c == ')' -> { parens--; out.append(c) }
                        c == '[' -> { brackets++; out.append(c) }
                        c == ']' -> { brackets--; out.append(c) }
                        parens == 0 && brackets == 0 && c in "{;}" -> {
                            if (c == '}') {
                                depth--
                                if (!out.endsWith("\n") && !out.endsWith("\t")) out.append('\n').append("\t".repeat(maxOf(0, depth)))
                            }
                            out.append(c).append('\n'); indent = true
                            if (c == '{') depth++
                        }
                        else -> out.append(c)
                    }
                }
            }
            if (depth < 0 || parens < 0 || brackets < 0) return null
            index++
        }
        return if (quote == null && !comment && !escaped && depth == 0 && parens == 0 && brackets == 0) out.toString() else null
    }
}
