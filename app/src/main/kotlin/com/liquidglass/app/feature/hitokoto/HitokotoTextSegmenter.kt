package com.liquidglass.app.feature.hitokoto

import kotlin.math.roundToLong

/**
 * Intelligent punctuation- and width-aware Hitokoto sentence segmenter.
 *
 * Rules:
 * - Splits along natural Chinese/English punctuation pauses first (keeping punctuation attached
 *   to the preceding clause — never leaving orphan punctuation at the start of a segment).
 * - Merges adjacent clauses as long as they fit comfortably within [maxWidthPx] * [maxLines].
 * - When a single clause has no punctuation and overflows, wraps along token boundaries so
 *   English words and consecutive numbers are NEVER arbitrarily split mid-word.
 * - Computes adaptive dwell time per segment based on reading length.
 */
object HitokotoTextSegmenter {

    private val LEADING_CLOSING_PUNCT = setOf(
        '，', '。', '！', '？', '；', '：', '、', '…', '—',
        ',', '.', '!', '?', ';', ':', '”', '’', '》', '」', '』', ')', ']'
    )

    /**
     * Segments [text] into balanced visual chunks where every chunk fits inside [maxWidthPx]
     * across at most [maxLines] lines according to [measureTextWidthPx].
     */
    fun segment(
        text: String,
        maxWidthPx: Float,
        maxLines: Int = 1,
        measureTextWidthPx: (String) -> Float
    ): List<String> {
        val cleaned = text.replace(Regex("""\s+"""), " ").trim()
        if (cleaned.isEmpty()) return emptyList()

        val safeWidth = maxWidthPx.coerceAtLeast(80f)
        // Slight safety factor for multi-line wrapping so text never clips near edges
        val lineBudgetPx = safeWidth * (if (maxLines <= 1) 0.96f else 0.94f * maxLines)

        if (measureTextWidthPx(cleaned) <= lineBudgetPx) {
            return listOf(cleaned)
        }

        val rawClauses = splitIntoClauses(cleaned)
        val result = mutableListOf<String>()
        var current = ""

        for (clause in rawClauses) {
            if (clause.isBlank()) continue
            val candidate = if (current.isEmpty()) clause else "$current$clause"
            if (measureTextWidthPx(candidate) <= lineBudgetPx) {
                current = candidate
            } else {
                if (current.isNotEmpty()) {
                    result.add(current.trim())
                    current = ""
                }
                if (measureTextWidthPx(clause) <= lineBudgetPx) {
                    current = clause
                } else {
                    // Clause itself exceeds budget -> split along safe token boundaries (protecting words/numbers)
                    val chunks = splitLongClauseSafely(clause, lineBudgetPx, measureTextWidthPx)
                    if (chunks.isNotEmpty()) {
                        for (i in 0 until chunks.lastIndex) {
                            result.add(chunks[i].trim())
                        }
                        current = chunks.last()
                    }
                }
            }
        }
        if (current.isNotBlank()) {
            result.add(current.trim())
        }

        return result.filter { it.isNotBlank() }.ifEmpty { listOf(cleaned) }
    }

    /**
     * Adaptive dwell duration per segment (ms) scaled smoothly by reading length.
     */
    fun dwellDurationMs(segment: String): Long {
        val len = segment.trim().length
        return (2_900L + (len * 165.0).roundToLong()).coerceIn(3_400L, 7_600L)
    }

    private val CLAUSE_BREAK_PUNCT = setOf(
        '。', '！', '？', '；', '：', '，', '、', '…', '—',
        '!', '?', ';', ':'
    )

    private fun splitIntoClauses(text: String): List<String> {
        val raw = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            sb.append(ch)
            val prevIsDigit = i > 0 && text[i - 1].isDigit()
            val nextIsDigit = i + 1 < text.length && text[i + 1].isDigit()
            val isBreak = ch in CLAUSE_BREAK_PUNCT ||
                ((ch == '.' || ch == ',') && !(prevIsDigit && nextIsDigit))
            if (isBreak) {
                // Consume trailing closing quotes/brackets/repeated punctuation so next clause never starts with punct
                while (i + 1 < text.length && text[i + 1] in LEADING_CLOSING_PUNCT) {
                    i++
                    sb.append(text[i])
                }
                val piece = sb.toString().trim()
                if (piece.isNotEmpty()) raw.add(piece)
                sb.clear()
            }
            i++
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) raw.add(tail)
        return raw.ifEmpty { listOf(text) }
    }

    private fun splitLongClauseSafely(
        clause: String,
        maxBudgetPx: Float,
        measureTextWidthPx: (String) -> Float
    ): List<String> {
        val tokens = tokenizePreservingWordsAndNumbers(clause)
        val out = mutableListOf<String>()
        val sb = StringBuilder()

        for (token in tokens) {
            val candidate = sb.toString() + token
            if (sb.isEmpty() || measureTextWidthPx(candidate) <= maxBudgetPx) {
                sb.append(token)
            } else {
                // Never leave orphan punctuation at the start of the next segment
                if (token.length == 1 && token[0] in LEADING_CLOSING_PUNCT) {
                    sb.append(token)
                    out.add(sb.toString().trim())
                    sb.clear()
                } else {
                    out.add(sb.toString().trim())
                    sb.clear()
                    sb.append(token.trimStart())
                }
            }
        }
        if (sb.isNotBlank()) {
            out.add(sb.toString().trim())
        }
        return out
    }

    /**
     * Tokenizes mixed CJK + Latin + numeric text so:
     * - English words (`[A-Za-z'-]+`) and consecutive numbers (`[0-9]+(?:[.,][0-9]+)*`) stay intact.
     * - Trailing closing punctuation (`。，！？；：、”’》` etc.) stays glued to the preceding token
     *   (Chinese kinsoku / 避头点 rule) so multi-line [FlowRow] NEVER leaves an orphan punctuation mark on a new line.
     */
    fun tokenizePreservingWordsAndNumbers(text: String): List<String> {
        val tokens = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val token = when {
                ch.isAsciiLetter() -> {
                    val start = i
                    while (i < text.length && (text[i].isAsciiLetter() || text[i] == '\'' || text[i] == '-')) i++
                    text.substring(start, i)
                }
                ch.isDigit() -> {
                    val start = i
                    while (i < text.length && (text[i].isDigit() || text[i] == '.' || text[i] == '%')) i++
                    text.substring(start, i)
                }
                else -> {
                    i++
                    ch.toString()
                }
            }
            if (tokens.isNotEmpty() && token.length == 1 && token[0] in LEADING_CLOSING_PUNCT) {
                tokens[tokens.lastIndex] = tokens.last() + token
            } else {
                tokens.add(token)
            }
        }
        return tokens
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'
}
