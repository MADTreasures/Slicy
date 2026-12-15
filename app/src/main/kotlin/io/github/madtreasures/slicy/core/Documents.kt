package io.github.madtreasures.slicy.core

/** A piece of a text that comes with the app, ready for a narrow screen. */
data class DocumentBlock(val text: String, val kind: Kind, val indent: Int = 0) {
    enum class Kind { HEADING, CENTERED, TEXT }
}

/**
 * Prepares a plain text file for a phone. The licence texts are written for 80 columns, with a line
 * break after every dozen words; shown as they are, each of their lines would be broken once more.
 * Here the lines of a paragraph become running text again. Nothing but white space changes.
 *
 * A line break is kept where it means something: after a short line, before an entry of a list
 * ("Source: …", an address), where the text is indented further, and in tables.
 */
object Documents {
    private const val WRAPPED_LENGTH = 50
    private const val CENTERED_INDENT = 12
    private val UNDERLINE = Regex("""^\s*(={3,}|-{3,})\s*$""")
    private val ENTRY = Regex("""^(\p{Lu}[\p{L} ]{1,30}: \S|https?://)""")
    private val COLUMNS = Regex("""\S( {3,})\S""")

    fun layout(text: String): List<DocumentBlock> =
        text.replace("\r\n", "\n").replace("\u000C", "\n\n")
            .split(Regex("""\n[ \t]*\n"""))
            .map { paragraph -> paragraph.lines().filter { it.isNotBlank() }.map { it.trimEnd().replace("\t", "    ") } }
            .filter { it.isNotEmpty() }
            .flatMap(::blocks)

    private fun indentOf(line: String): Int = line.length - line.trimStart().length

    private fun blocks(lines: List<String>): List<DocumentBlock> {
        // a title that is underlined, and what follows it without an empty line
        if (lines.size >= 2 && UNDERLINE.matches(lines[1])) {
            val heading = DocumentBlock(lines[0].trim(), DocumentBlock.Kind.HEADING)
            return listOf(heading) + if (lines.size > 2) blocks(lines.drop(2)) else emptyList()
        }
        if (lines.all { indentOf(it) >= CENTERED_INDENT }) {
            return listOf(DocumentBlock(lines.joinToString("\n") { it.trim() }, DocumentBlock.Kind.CENTERED))
        }
        val indent = lines.minOf(::indentOf)
        val out = StringBuilder()
        for ((index, line) in lines.withIndex()) {
            val content = line.trim()
            val table = COLUMNS.containsMatchIn(content)
            if (index > 0) {
                val previous = lines[index - 1]
                val keepBreak = previous.trim().length < WRAPPED_LENGTH ||
                    indentOf(line) > indentOf(previous) ||
                    ENTRY.containsMatchIn(content) ||
                    table || COLUMNS.containsMatchIn(previous.trim())
                out.append(if (keepBreak) "\n" else " ")
                // what is indented further belongs to the line above it
                if (keepBreak && indentOf(line) > indent) out.append("    ")
            }
            // the columns of a table cannot be kept in a narrow, proportional type
            out.append(if (table) content.replace(Regex(" {3,}"), " – ") else content)
        }
        return listOf(DocumentBlock(out.toString(), DocumentBlock.Kind.TEXT, indent.coerceAtMost(8)))
    }
}
