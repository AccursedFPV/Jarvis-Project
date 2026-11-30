package com.jarvisproject.app

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MarkdownTest {
    private val reply = """
        Here is your week:

        | Day | Clock in | Lunch out | Lunch in | Clock out | Worked |
        | --- | --- | --- | --- | --- | --- |
        | Monday, November 23 | 8:50 AM | 1:00 PM | 1:31 PM | 5:21 PM | 8 hours |
        | Thursday, November 26 | Paid holiday | - | - | - | 8 hours |

        **Week 1 total:** 40 hours
        - Rule: never clock out before 5:15 PM
    """.trimIndent()

    @Test
    fun tableIsParsed() {
        val blocks = Markdown.blocks(reply)
        val table = blocks.filterIsInstance<Markdown.Block.Table>().single()
        assertEquals(listOf("Day", "Clock in", "Lunch out", "Lunch in", "Clock out", "Worked"), table.header)
        assertEquals(2, table.rows.size)
        assertEquals("Paid holiday", table.rows[1][1])
        assertEquals(3, blocks.size)  // text, table, text
    }

    @Test
    fun pipesWithoutASeparatorLineStayText() {
        val blocks = Markdown.blocks("a | b | c\n| just | text |")
        assertTrue(blocks.none { it is Markdown.Block.Table })
    }

    @Test
    fun spokenTextSkipsTheTable() {
        val spoken = Markdown.spoken(reply)
        assertTrue(spoken, spoken.contains("I've put the table on screen."))
        assertFalse(spoken, spoken.contains("|"))
        assertFalse(spoken, spoken.contains("8:50 AM"))
        assertFalse(spoken, spoken.contains("**"))
    }

    @Test
    fun boldAndBulletsRender() {
        val html = Markdown.html(listOf("**Week 1 total:** 40 hours", "- Rule: one"))
        val bold = html.getSpans(0, html.length, StyleSpan::class.java).any { it.style == Typeface.BOLD }
        assertTrue(bold)
        assertFalse(html.toString().contains("**"))
        assertTrue(html.toString().contains("• Rule: one"))
    }

    @Test
    fun replyBubbleShowsARealTable() {
        val ctx = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val views = Markdown.views(ctx, reply, 0, 0, 0, 1f)
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        val table = views.flatMap { all(it) }.filterIsInstance<TableLayout>().single()
        assertEquals(3, table.childCount)  // header + 2 rows
        val firstRow = table.getChildAt(1) as TableRow
        assertEquals("Monday, November 23", (firstRow.getChildAt(0) as TextView).text.toString())
        assertEquals(6, firstRow.childCount)
    }
}
