package com.zhixu.app.feature.hitokoto

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Intelligent punctuation- and width-aware Hitokoto semantic line breaker & segmenter.
 *
 * Rules:
 * - Splits along natural Chinese/English semantic punctuation (`，。？！；：、…—` etc.) first,
 *   keeping closing punctuation/quotes attached to the preceding clause (避头点 / kinsoku).
 * - Avoids stranding opening quotes/brackets at line ends (避尾点).
 * - Keeps English words and numbers intact (`tokenizePreservingWordsAndNumbers`).
 * - Balances multi-line splits to avoid orphan 1-2 character widow lines.
 * - Supports both compact (2–3 lines) and expanded (2–4 centered lines) layouts cleanly.
 */
object HitokotoTextSegmenter {

    private val LEADING_CLOSING_PUNCT = setOf(
        '，', '。', '！', '？', '；', '：', '、', '…', '—',
        ',', '.', '!', '?', ';', ':', '”', '’', '》', '」', '』', ')', ']'
    )

    private val TRAILING_OPENING_PUNCT = setOf(
        '“', '‘', '《', '「', '『', '(', '['
    )

    private val CLAUSE_BREAK_PUNCT = setOf(
        '。', '！', '？', '；', '：', '，', '、', '…', '—',
        '!', '?', ';', ':'
    )

    /**
     * Breaks [text] into visually balanced, semantically intact lines fitting within [maxWidthPx].
     * Prioritizes natural punctuation boundaries (`，`, `。`, `？`, `！`, `；`, etc.) before wrapping
     * inside a clause, and protects against orphan punctuation or 1–2 char widow lines.
     */
    fun breakIntoLines(
        text: String,
        maxWidthPx: Float,
        measureTextWidthPx: (String) -> Float
    ): List<String> {
        val cleaned = text.replace(Regex("""\s+"""), " ").trim()
        if (cleaned.isEmpty()) return emptyList()

        val safeWidth = maxWidthPx.coerceAtLeast(80f) * 0.96f
        if (measureTextWidthPx(cleaned) <= safeWidth) {
            return listOf(cleaned)
        }

        val clauses = splitIntoClauses(cleaned)
        if (clauses.size > 1) {
            val clauseLines = packClausesIntoBalancedLines(clauses, safeWidth, measureTextWidthPx)
            if (clauseLines.isNotEmpty()) {
                return clauseLines
            }
        }

        return wrapClauseBalanced(cleaned, safeWidth, measureTextWidthPx)
    }

    /**
     * Groups pre-broken [lines] into pages of at most [maxLinesPerPage] lines so even an
     * extraordinarily long quote stays readable without truncation or forced font shrinking.
     */
    fun paginateLines(lines: List<String>, maxLinesPerPage: Int): List<List<String>> {
        if (lines.isEmpty()) return emptyList()
        val safePerPage = maxLinesPerPage.coerceAtLeast(1)
        if (lines.size <= safePerPage) return listOf(lines)
        return lines.chunked(safePerPage)
    }

    /**
     * Legacy segment API preserved for backward compatibility.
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
                    val chunks = wrapClauseBalanced(clause, lineBudgetPx, measureTextWidthPx)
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

    private fun packClausesIntoBalancedLines(
        clauses: List<String>,
        maxWidthPx: Float,
        measureTextWidthPx: (String) -> Float
    ): List<String> {
        // Track each line as a list of clauses so we can rebalance the final two lines cleanly
        val lineClauses = mutableListOf<MutableList<String>>()
        var current = mutableListOf<String>()

        fun flushCurrent() {
            if (current.isNotEmpty()) {
                lineClauses.add(current)
                current = mutableListOf()
            }
        }

        for (clause in clauses) {
            if (clause.isBlank()) continue
            val currentText = current.joinToString("")
            val combined = if (currentText.isEmpty()) clause else "$currentText$clause"
            if (current.isNotEmpty() && measureTextWidthPx(combined) <= maxWidthPx) {
                current.add(clause)
            } else if (current.isEmpty() && measureTextWidthPx(clause) <= maxWidthPx) {
                current.add(clause)
            } else {
                flushCurrent()
                if (measureTextWidthPx(clause) <= maxWidthPx) {
                    current.add(clause)
                } else {
                    // Single clause exceeds line width -> wrap it with anti-widow balancing
                    val wrapped = wrapClauseBalanced(clause, maxWidthPx, measureTextWidthPx)
                    for (i in 0 until wrapped.lastIndex) {
                        lineClauses.add(mutableListOf(wrapped[i]))
                    }
                    wrapped.lastOrNull()?.let { lastPart ->
                        current.add(lastPart)
                    }
                }
            }
        }
        flushCurrent()

        // Rebalance last two lines when shifting one clause makes widths noticeably more balanced
        if (lineClauses.size >= 2) {
            val prev = lineClauses[lineClauses.lastIndex - 1]
            val last = lineClauses.last()
            if (prev.size >= 2) {
                val moved = prev.last()
                val prevBeforeW = measureTextWidthPx(prev.joinToString(""))
                val lastBeforeW = measureTextWidthPx(last.joinToString(""))
                val prevAfterText = prev.dropLast(1).joinToString("")
                val lastAfterText = moved + last.joinToString("")
                val prevAfterW = measureTextWidthPx(prevAfterText)
                val lastAfterW = measureTextWidthPx(lastAfterText)
                if (lastAfterW <= maxWidthPx &&
                    abs(prevAfterW - lastAfterW) + 8f < abs(prevBeforeW - lastBeforeW)
                ) {
                    prev.removeAt(prev.lastIndex)
                    last.add(0, moved)
                }
            }
        }

        return lineClauses
            .map { it.joinToString("").trim() }
            .filter { it.isNotEmpty() }
    }

    private fun wrapClauseBalanced(
        clause: String,
        maxWidthPx: Float,
        measureTextWidthPx: (String) -> Float
    ): List<String> {
        val tokens = tokenizePreservingWordsAndNumbers(clause)
        if (tokens.isEmpty()) return listOf(clause)

        val lineTokens = mutableListOf<MutableList<String>>()
        var current = mutableListOf<String>()

        for (token in tokens) {
            val candidate = current.joinToString("") + token
            if (current.isEmpty() || measureTextWidthPx(candidate) <= maxWidthPx) {
                current.add(token)
            } else {
                // Keep closing punctuation attached to preceding line (never orphan at line start)
                if (token.length == 1 && token[0] in LEADING_CLOSING_PUNCT) {
                    current.add(token)
                    lineTokens.add(current)
                    current = mutableListOf()
                } else {
                    // Avoid stranding an opening quote/bracket at the very end of the previous line
                    val trailingOpener = if (current.size > 1 && current.last().length == 1 &&
                        current.last()[0] in TRAILING_OPENING_PUNCT
                    ) {
                        current.removeAt(current.lastIndex)
                    } else {
                        null
                    }
                    lineTokens.add(current)
                    current = mutableListOf()
                    if (trailingOpener != null) current.add(trailingOpener)
                    val trimmedToken = token.trimStart()
                    if (trimmedToken.isNotEmpty()) current.add(trimmedToken)
                }
            }
        }
        if (current.isNotEmpty()) {
            lineTokens.add(current)
        }

        // Anti-widow rebalance for the final two lines: prevent 1-2 lonely chars on the last line
        if (lineTokens.size >= 2) {
            val prev = lineTokens[lineTokens.lastIndex - 1]
            val last = lineTokens.last()
            while (last.joinToString("").length <= 2 && prev.size >= 4) {
                val candidateMove = prev.last()
                val newLastText = candidateMove + last.joinToString("")
                if (measureTextWidthPx(newLastText) <= maxWidthPx) {
                    prev.removeAt(prev.lastIndex)
                    last.add(0, candidateMove)
                } else {
                    break
                }
            }
        }

        return lineTokens
            .map { it.joinToString("").trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(clause) }
    }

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

    /**
     * Tokenizes mixed CJK + Latin + numeric text so:
     * - English words (`[A-Za-z'-]+`) and consecutive numbers (`[0-9]+(?:[.,][0-9]+)*`) stay intact.
     * - Trailing closing punctuation (`。，！？；：、”’》` etc.) stays glued to the preceding token
     *   (Chinese kinsoku / 避头点 rule) so multi-line layout NEVER leaves an orphan punctuation mark on a new line.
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
