package me.rxresu.core.voice

// "Write numbers as digits" for transcripts (web `writeNumbersAsDigits` in recorder.ts).

private val SMALL =
    listOf(
        "zero",
        "one",
        "two",
        "three",
        "four",
        "five",
        "six",
        "seven",
        "eight",
        "nine",
        "ten",
        "eleven",
        "twelve",
        "thirteen",
        "fourteen",
        "fifteen",
        "sixteen",
        "seventeen",
        "eighteen",
        "nineteen",
    )
private val TENS =
    listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
private val SCALES = mapOf("thousand" to 1000, "million" to 1_000_000)
private val WORD = "(?:${(SMALL + TENS + "hundred" + SCALES.keys).joinToString("|")})\\b"
// "fifty four", "twenty-five", "one hundred and twenty": "and" only joins after hundred/thousand.
private val NUMBER = "\\b$WORD(?:(?:[\\s-]+|(?<=hundred|thousand)\\s+and\\s+)$WORD)*"
private const val PERCENT = "\\s+per\\s?cent\\b"
private val RANGE = Regex("($NUMBER)(\\s+to\\s+)($NUMBER)($PERCENT)", RegexOption.IGNORE_CASE)
private val PHRASE = Regex("($NUMBER)($PERCENT)?", RegexOption.IGNORE_CASE)

/** The value of spelled-out English number words, or null when they don't form one. */
private fun parse(phrase: String): Int? {
    var total = 0
    var current = 0
    var last: String? = null
    for (word in phrase.lowercase().split(Regex("[\\s-]+"))) {
        val small = SMALL.indexOf(word)
        val ten = TENS.indexOf(word)
        when {
            word == "and" -> continue
            small >= 0 -> {
                if (last == "small" || (last == "ten" && (small == 0 || small >= 10))) return null
                current += small
                last = "small"
            }
            ten >= 0 -> {
                if (last == "small" || last == "ten") return null
                current += (ten + 2) * 10
                last = "ten"
            }
            word == "hundred" -> {
                if ((last != "small" && last != "ten") || current >= 100) return null
                current *= 100
                last = "hundred"
            }
            else -> {
                if (last == null || last == "scale") return null
                total += current * (SCALES[word] ?: 1)
                current = 0
                last = "scale"
            }
        }
    }
    return total + current
}

/**
 * Rewrites spelled-out numbers as digits: "fifty four to seventy one percent" → "54% to 71%".
 * Numbers under ten stay words unless they're a percentage; everything else is left alone.
 */
fun writeNumbersAsDigits(text: String): String =
    RANGE.replace(text, "$1$4$2$3$4").let { ranged ->
        PHRASE.replace(ranged) { match ->
            val percent = match.groupValues[2].isNotEmpty()
            val value = parse(match.groupValues[1])
            when {
                value == null || (value < 10 && !percent) -> match.value
                percent -> "$value%"
                else -> value.toString()
            }
        }
    }
