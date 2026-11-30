package com.jarvisproject.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Html
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView

/**
 * Just enough Markdown for chat replies, drawn with plain Android views:
 * tables (as real tables), **bold**, *italic*, `code`, headings and lists.
 */
object Markdown {
    sealed class Block {
        data class Text(val lines: List<String>) : Block()
        data class Table(val header: List<String>, val rows: List<List<String>>) : Block()
    }

    private val separator = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    private fun isTableLine(line: String) = line.trim().startsWith("|") && line.trim().count { it == '|' } >= 2

    private fun cells(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    /** Split a reply into text and table blocks. A table needs a |---| line under its header. */
    fun blocks(text: String): List<Block> {
        val lines = text.replace("\r\n", "\n").split("\n")
        val out = mutableListOf<Block>()
        val pending = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            if (isTableLine(lines[i]) && i + 1 < lines.size && separator.matches(lines[i + 1])) {
                if (pending.isNotEmpty()) { out.add(Block.Text(pending.toList())); pending.clear() }
                val header = cells(lines[i])
                val rows = mutableListOf<List<String>>()
                i += 2
                while (i < lines.size && isTableLine(lines[i])) {
                    if (!separator.matches(lines[i])) rows.add(cells(lines[i]))
                    i++
                }
                out.add(Block.Table(header, rows))
                continue
            }
            pending.add(lines[i])
            i++
        }
        if (pending.isNotEmpty()) out.add(Block.Text(pending.toList()))
        return out.filter { it !is Block.Text || it.lines.any { line -> line.isNotBlank() } }
    }

    /** What the voice should say: no table cells, no Markdown symbols. */
    fun spoken(text: String): String {
        val parts = blocks(text).map { block ->
            when (block) {
                is Block.Table -> "I've put the table on screen."
                is Block.Text -> block.lines.joinToString("\n")
            }
        }
        return parts.joinToString("\n")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[*_#`>|]"), "")
            .replace("Learned:", ". Learned:")
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** One line of inline Markdown to HTML. */
    fun inline(s: String): String {
        var h = escape(s)
        h = h.replace(Regex("`([^`]+)`"), "<tt>$1</tt>")
        h = h.replace(Regex("\\*\\*(.+?)\\*\\*"), "<b>$1</b>")
        h = h.replace(Regex("__(.+?)__"), "<b>$1</b>")
        h = h.replace(Regex("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![*\\w])"), "<i>$1</i>")
        return h
    }

    fun html(lines: List<String>): Spanned {
        val sb = StringBuilder()
        for ((n, raw) in lines.withIndex()) {
            val line = raw.trimEnd()
            val heading = Regex("^#{1,6}\\s+(.*)").find(line)
            val bullet = Regex("^\\s*[-*+]\\s+(.*)").find(line)
            sb.append(
                when {
                    heading != null -> "<b>" + inline(heading.groupValues[1]) + "</b>"
                    bullet != null -> "&#8226; " + inline(bullet.groupValues[1])
                    else -> inline(line)
                }
            )
            if (n < lines.size - 1) sb.append("<br>")
        }
        return Html.fromHtml(sb.toString(), Html.FROM_HTML_MODE_COMPACT)
    }

    /** Views for one reply, to stack inside a bubble. */
    fun views(context: Context, text: String, textColor: Int, linkColor: Int, border: Int, density: Float): List<View> {
        fun dp(v: Int) = (v * density).toInt()
        return blocks(text).map { block ->
            when (block) {
                is Block.Text -> TextView(context).apply {
                    this.text = html(block.lines)
                    setTextColor(textColor)
                    textSize = 16f
                    setLineSpacing(0f, 1.15f)
                    setTextIsSelectable(true)
                    Linkify.addLinks(this, Linkify.WEB_URLS)
                    movementMethod = LinkMovementMethod.getInstance()
                    setLinkTextColor(linkColor)
                }
                is Block.Table -> {
                    val table = TableLayout(context).apply { isStretchAllColumns = false }
                    val width = maxOf(block.header.size, block.rows.maxOfOrNull { it.size } ?: 0)
                    fun row(values: List<String>, head: Boolean) = TableRow(context).apply {
                        for (c in 0 until width) {
                            addView(TextView(context).apply {
                                this.text = Html.fromHtml(inline(values.getOrElse(c) { "" }), Html.FROM_HTML_MODE_COMPACT)
                                setTextColor(textColor)
                                textSize = 14f
                                if (head) setTypeface(typeface, Typeface.BOLD)
                                setPadding(dp(8), dp(6), dp(8), dp(6))
                                background = GradientDrawable().apply {
                                    setColor(if (head) Color.argb(40, 255, 255, 255) else Color.TRANSPARENT)
                                    setStroke(1, border)
                                }
                            })
                        }
                    }
                    table.addView(row(block.header, true))
                    for (r in block.rows) table.addView(row(r, false))
                    HorizontalScrollView(context).apply {
                        isHorizontalScrollBarEnabled = true
                        setPadding(0, dp(6), 0, dp(6))
                        addView(table)
                    }
                }
            }
        }
    }
}
