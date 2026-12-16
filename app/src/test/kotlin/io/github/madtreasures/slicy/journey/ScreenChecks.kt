package io.github.madtreasures.slicy.journey

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.ui.INFO_BOX_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/**
 * What every test that looks at the screens checks on each of them, whatever the size of the
 * phone and of its font: that no explanation stands on a screen unasked, that every ⓘ opens its
 * box, and that no text is cut off.
 */
class ScreenChecks(private val rule: ComposeTestRule, private val context: () -> Context, private val idle: () -> Unit = { rule.waitForIdle() }) {
    /**
     * Texts that may give way to "…" when there is no room: names that the user chose or that come
     * from files, and the first line of a long message whose ⓘ holds all of it.
     */
    val names = mutableSetOf<String>()

    /** The ⓘ on pages that were opened already: each one is opened once per test. */
    private val opened = mutableSetOf<String>()

    /**
     * Explanations that come from the engine (the tooltips of its settings, long messages), by a
     * name for the failure message: a test adds them once the engine runs ([Explanations.engineTooltips]).
     * They may stand nowhere but in an info box either.
     */
    val engineTexts = mutableMapOf<String, String>()

    /** Every info box that was opened: what its ⓘ is called, and the text in it. */
    val boxes = mutableListOf<Pair<String, String>>()

    private fun text(id: Int, vararg args: Any): String = context().getString(id, *args)

    private fun exists(matcher: SemanticsMatcher): Boolean = rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun allNodes(): List<SemanticsNode> = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { root ->
        val nodes = ArrayList<SemanticsNode>()
        fun collect(node: SemanticsNode) {
            nodes.add(node)
            node.children.forEach { collect(it) }
        }
        collect(root)
        nodes
    }

    private fun SemanticsNode.text(): String? = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }

    // --- explanations -----------------------------------------------------------------------------

    /** The texts of all the app's explanations ([Explanations]). Placeholders stand for anything. */
    private val explanations: List<Pair<String, Regex>> by lazy {
        Explanations.texts(context()).map { (name, template) ->
            name to Regex(template.split(Regex("%\\d+\\$[sd]")).joinToString(".*") { Regex.escape(it) }, RegexOption.DOT_MATCHES_ALL)
        }
    }

    /**
     * Explanations and operating hints are not written onto the screens: each one waits in an info
     * box until its ⓘ is tapped. Fails if one of them can be read anywhere else.
     */
    fun assertExplanationsAreHidden() {
        assertTrue("the explanations are known", explanations.size > 50)
        val visible = ArrayList<String>()
        for (root in rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()) {
            fun collect(node: SemanticsNode) {
                if (node.config.getOrNull(SemanticsProperties.TestTag) != INFO_BOX_TAG) node.text()?.let { visible.add(it) }
                node.children.forEach { collect(it) }
            }
            collect(root)
        }
        for (text in visible) {
            for ((name, pattern) in explanations) {
                if (pattern.containsMatchIn(text)) fail("The explanation \"$name\" stands on the screen without its info box: \"$text\"")
            }
            val plain = text.squeezed()
            for ((name, explanation) in engineTexts) {
                if (plain.contains(explanation.squeezed())) fail("The engine's explanation \"$name\" stands on the screen without its info box: \"$text\"")
            }
        }
    }

    private fun String.squeezed(): String = trim().replace(Regex("\\s+"), " ")

    // --- the ⓘ ----------------------------------------------------------------------------------

    /**
     * Taps every ⓘ on the screen – in the dialog in front, if one is open: each has to be in reach,
     * open exactly one box with an explanation in it, and that box has to close again. An ⓘ on a
     * page is tapped once per test; one in a dialog or menu every time, because dialogs with the
     * same title can hold different boxes (the question before going back to the values of a
     * profile, for a filament and for the print settings).
     */
    fun assertEveryInfoOpens() {
        val prefix = text(R.string.info_description, "")
        val box = hasTestTag(INFO_BOX_TAG)
        // a box that is open is what is in front: there is nothing else to tap
        if (exists(box)) return
        val symbol = SemanticsMatcher("an ⓘ") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith(prefix) }
        } and hasClickAction()
        // what is in front is what a tap reaches
        val popup = exists(isPopup())
        val dialog = exists(isDialog())
        val scope = when {
            popup -> symbol and hasAnyAncestor(isPopup())
            dialog -> symbol and hasAnyAncestor(isDialog())
            else -> symbol
        }
        val descriptions = rule.onAllNodes(scope).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .filter { it.startsWith(prefix) }
            .distinct()
        for (description in descriptions) {
            if (!popup && !dialog && !opened.add(description)) continue
            val node = rule.onAllNodes(scope and hasContentDescription(description)).onFirst()
            runCatching { node.performScrollTo() }
            idle()
            runCatching { node.assertIsDisplayed() }.onFailure { fail("The ⓘ \"$description\" is out of reach: ${it.message}") }
            node.performClick()
            idle()
            val boxes = rule.onAllNodes(box).fetchSemanticsNodes()
            assertEquals("one box opens for \"$description\"", 1, boxes.size)
            val explanation = boxes.single().text().orEmpty()
            assertTrue("the box of \"$description\" explains something: \"$explanation\"", explanation.trim().length > 3)
            this.boxes.add(description to explanation)
            // for the record of which explanations the tests have opened
            val known = explanations.filter { (_, pattern) -> pattern.containsMatchIn(explanation) }.map { it.first }
            println("info box opened: " + known.ifEmpty { listOf("(no string of the app: $description)") }.joinToString(", "))
            val close = hasClickAction() and hasText(text(R.string.action_close)) and hasAnyAncestor(isDialog() and hasAnyDescendant(box))
            assertTrue("the box of \"$description\" can be closed", exists(close))
            rule.onNode(close).performClick()
            idle()
            assertTrue("the box of \"$description\" closes", !exists(box))
        }
    }

    // --- texts that do not fit ------------------------------------------------------------------

    /**
     * Fails if a text on the screen is cut off: if it has fewer lines than it needs, is wider than
     * its place, ends in "…" or splits a word between two letters (only [names] may do these two),
     * or reaches beyond the element around it; and if something that can be tapped scrolls in an
     * area too small to ever show it whole.
     */
    fun assertNothingIsCut(where: String) {
        val problems = ArrayList<String>()
        for (node in allNodes()) {
            val text = node.text() ?: continue
            if (text.isBlank()) continue
            val results = ArrayList<TextLayoutResult>()
            runCatching { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) }
            val layout = results.firstOrNull()
            if (layout != null) {
                val last = layout.lineCount - 1
                val ellipsized = last >= 0 && layout.isLineEllipsized(last)
                val name = names.any { text.contains(it) }
                // a plain text reports a layout redone at the widest width it was offered, so it is
                // the width of each line that tells whether the text fits, not that of the paragraph
                val tooWide = (0 until layout.lineCount).any { line -> layout.getLineRight(line) - layout.getLineLeft(line) - layout.size.width > 1f }
                val split = layout.splitWord()
                when {
                    ellipsized && !name -> problems.add("\"$text\" ends in \"…\"")
                    layout.didOverflowHeight && !ellipsized -> problems.add("\"$text\" does not get the lines it needs (${layout.size.height} px high)")
                    tooWide -> problems.add("\"$text\" is wider than its place")
                    split != null && !name -> problems.add("\"$text\" breaks the word \"$split\" in the middle")
                }
            }
            if (!inScrollingContainer(node) && node.size.width > 0 && node.size.height > 0) {
                val full = Rect(node.positionInRoot.x, node.positionInRoot.y, node.positionInRoot.x + node.size.width, node.positionInRoot.y + node.size.height)
                val shown = node.boundsInRoot
                if (shown.width < full.width - 1 || shown.height < full.height - 1) problems.add("\"$text\" is covered by the edge around it ($shown of $full)")
            }
        }
        problems += tooLittleRoomToScroll()
        if (problems.isNotEmpty()) fail("Cut off on \"$where\":\n" + problems.distinct().joinToString("\n"))
    }

    /**
     * What can be tapped and scrolls with what is around it can be brought into view only as far as
     * the scrolling area reaches: a button in an area that is less high (or wide) than the button
     * stays cut off however it is scrolled – a card on a plate that has no height left. The size of
     * the area counts, not the part of it that is in view now: an area can be scrolled into view
     * itself, by the page around it.
     */
    private fun tooLittleRoomToScroll(): List<String> {
        val problems = ArrayList<String>()
        for (node in allNodes()) {
            if (!node.config.contains(SemanticsActions.OnClick) || node.size.width <= 0 || node.size.height <= 0) continue
            nearestScrolling(node, SemanticsProperties.VerticalScrollAxisRange)?.let { area ->
                val room = area.size.height
                if (room < node.size.height - 1) problems.add("\"${name(node)}\" is ${node.size.height} px high, and the area it scrolls in only $room px")
            }
            nearestScrolling(node, SemanticsProperties.HorizontalScrollAxisRange)?.let { area ->
                val room = area.size.width
                if (room < node.size.width - 1) problems.add("\"${name(node)}\" is ${node.size.width} px wide, and the area it scrolls in only $room px")
            }
        }
        return problems
    }

    private fun name(node: SemanticsNode): String = label(node).ifEmpty { "an element without a name" }

    /** What a person would call the element: its text, its description, or the text inside it. */
    private fun label(node: SemanticsNode): String {
        node.text()?.let { return it }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.let { return it.joinToString(" ") }
        for (child in node.children) label(child).takeIf { it.isNotEmpty() }?.let { return it }
        return ""
    }

    private fun nearestScrolling(node: SemanticsNode, axis: SemanticsPropertyKey<*>): SemanticsNode? {
        var parent = node.parent
        while (parent != null) {
            if (parent.config.contains(axis)) return parent
            parent = parent.parent
        }
        return null
    }

    /**
     * The word that a line break splits between two of its letters, if there is one. Only words of
     * letters count: a number, an address or a code may break where it has to.
     */
    private fun TextLayoutResult.splitWord(): String? {
        val text = layoutInput.text.text
        for (line in 0 until lineCount - 1) {
            val end = getLineEnd(line)
            if (end !in 1 until text.length || !text[end - 1].isLetter() || !text[end].isLetter()) continue
            var from = end
            while (from > 0 && !text[from - 1].isWhitespace()) from--
            var to = end
            while (to < text.length && !text[to].isWhitespace()) to++
            val word = text.substring(from, to)
            if (word.all { it.isLetter() || it == '-' }) return word
        }
        return null
    }

    private fun inScrollingContainer(node: SemanticsNode): Boolean {
        var parent = node.parent
        while (parent != null) {
            if (parent.config.contains(SemanticsProperties.VerticalScrollAxisRange) || parent.config.contains(SemanticsProperties.HorizontalScrollAxisRange)) return true
            parent = parent.parent
        }
        return false
    }
}
