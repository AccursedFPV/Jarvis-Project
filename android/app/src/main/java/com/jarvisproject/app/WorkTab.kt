package com.jarvisproject.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * The Work tab: the time log as a week, from the same log Jarvis keeps on the
 * server. Swipe or tap the arrows for other weeks, tap a day to edit it, and
 * stamp punches with the buttons at the bottom (the phone's current time).
 */
class WorkTab(
    private val activity: Activity,
    private val client: () -> JarvisClient,
    private val colors: Colors,
) {
    data class Colors(val bg: Int, val panel: Int, val accent: Int, val text: Int, val dim: Int, val border: Int)

    private val ui = Handler(Looper.getMainLooper())
    private var week = "today"
    private var data: JSONObject? = null
    private var loading = false
    // A week asked for while another was loading: shown next, not dropped.
    private var queued: String? = null

    private lateinit var header: TextView
    private lateinit var summary: TextView
    private lateinit var days: LinearLayout
    private lateinit var scroll: ScrollView
    private val punchButtons = mutableMapOf<String, Button>()

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private fun box(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    val view: View by lazy { build() }

    private fun build(): View {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val nav = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), 0)
        }
        fun arrow(label: String, step: Int) = Button(activity).apply {
            text = label
            textSize = 18f
            setTextColor(colors.text)
            background = box(colors.bg, 18, colors.border)
            setOnClickListener { shift(step) }
        }
        header = TextView(activity).apply {
            setTextColor(colors.text)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setOnClickListener { week = "today"; load() }  // tap the title: back to this week
        }
        nav.addView(arrow("<", -1), LinearLayout.LayoutParams(dp(52), dp(44)))
        nav.addView(header, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        nav.addView(arrow(">", 1), LinearLayout.LayoutParams(dp(52), dp(44)))
        root.addView(nav)

        summary = TextView(activity).apply {
            setTextColor(colors.dim)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(2), dp(12), dp(6))
        }
        root.addView(summary)

        days = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        scroll = ScrollView(activity).apply { addView(days) }
        // Swipe left or right for the next or previous week.
        val swipe = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                if (abs(dx) > dp(80) && abs(dx) > abs(e2.y - e1.y) * 1.5f) {
                    shift(if (dx < 0) 1 else -1)
                    return true
                }
                return false
            }
        })
        scroll.setOnTouchListener { _, event -> swipe.onTouchEvent(event); false }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val grid = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(12))
        }
        val labels = listOf("clock_in" to "Clock in", "lunch_out" to "Lunch out", "lunch_in" to "Lunch in", "clock_out" to "Clock out")
        for (pair in labels.chunked(2)) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for ((i, item) in pair.withIndex()) {
                val (field, label) = item
                val button = Button(activity).apply {
                    text = label
                    isAllCaps = false
                    textSize = 16f
                    setTextColor(colors.text)
                    background = box(colors.panel, 14, colors.border)
                    setOnClickListener { punch(field, label) }
                }
                punchButtons[field] = button
                val params = LinearLayout.LayoutParams(0, dp(54), 1f)
                params.setMargins(if (i == 0) 0 else dp(6), dp(4), if (i == 0) dp(6) else 0, dp(4))
                row.addView(button, params)
            }
            grid.addView(row)
        }
        root.addView(grid)
        return root
    }

    // ------------------------------------------------------------------ data

    fun load(target: String = week) {
        if (loading) {
            queued = target
            return
        }
        loading = true
        if (::summary.isInitialized && data == null) summary.text = "loading..."
        Thread {
            val result = runCatching { client().timelog(target) }
            ui.post {
                loading = false
                val next = queued
                queued = null
                if (next != null && next != target) {
                    load(next)
                    return@post
                }
                result.onSuccess { show(it) }
                    .onFailure { summary.text = "Could not load the time log: ${it.message}" }
            }
        }.start()
    }

    private fun shift(weeks: Int) {
        // Step from the week last asked for, so three quick taps go back three weeks.
        val from = queued ?: week.takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }
            ?: data?.optString("week_start") ?: return
        val cal = Calendar.getInstance()
        cal.time = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(from) ?: return
        cal.add(Calendar.DAY_OF_MONTH, 7 * weeks)
        week = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        load(week)
    }

    private fun save(body: JSONObject, done: String) {
        Thread {
            val result = runCatching { client().saveDay(body) }
            ui.post {
                result.onSuccess {
                    show(it)
                    Toast.makeText(activity, done, Toast.LENGTH_SHORT).show()
                }.onFailure { Toast.makeText(activity, "Not saved: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    /** Stamp the phone's current time on today. */
    private fun punch(field: String, label: String) {
        val now = Date()
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val time = SimpleDateFormat("h:mm a", Locale.US).format(now)
        val today = todayEntry()
        val existing = today?.optString(field)?.takeIf { it.isNotBlank() && it != "null" }
        val body = JSONObject().put("date", day).put(field, time)
        week = day
        if (existing != null) {
            AlertDialog.Builder(activity)
                .setMessage("$label is already $existing today. Change it to $time?")
                .setPositiveButton("Change") { _, _ -> save(body, "$label $time") }
                .setNegativeButton("Keep", null)
                .show()
        } else {
            save(body, "$label $time")
        }
    }

    private fun todayEntry(): JSONObject? {
        val list = data?.optJSONArray("days") ?: return null
        for (i in 0 until list.length()) {
            val d = list.getJSONObject(i)
            if (d.optBoolean("today")) return d
        }
        return null
    }

    // ------------------------------------------------------------------- view

    private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    fun show(week: JSONObject) {
        data = week
        header.text = week.optString("title")
        summary.text = "Week ${week.optString("week_total")}  ·  Pay period ${week.optString("period")}: ${week.optString("period_total")}"
        days.removeAllViews()
        val list = week.optJSONArray("days")
        for (i in 0 until (list?.length() ?: 0)) days.addView(card(list!!.getJSONObject(i)))
        val notes = week.optJSONArray("notes")
        for (i in 0 until (notes?.length() ?: 0)) {
            days.addView(TextView(activity).apply {
                text = "Note: " + notes!!.getString(i)
                setTextColor(Color.parseColor("#F2B84B"))
                textSize = 13f
                setPadding(dp(4), dp(4), dp(4), dp(2))
            })
        }
        // Highlight the next punch due today; dim the rest.
        val next = todayEntry()?.str("next")
        for ((field, button) in punchButtons) {
            button.background = if (field == next) box(colors.accent, 14) else box(colors.panel, 14, colors.border)
            button.setTextColor(if (field == next) Color.WHITE else colors.text)
        }
    }

    private fun card(d: JSONObject): View {
        val today = d.optBoolean("today")
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = box(colors.panel, 14, if (today) colors.accent else colors.border)
            isClickable = true
            setOnClickListener { edit(d) }
        }
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(TextView(activity).apply {
            text = d.optString("label").uppercase(Locale.US) + if (today) "  ·  TODAY" else ""
            setTextColor(if (today) colors.accent else colors.text)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val worked = when {
            d.optBoolean("holiday") -> "Paid holiday " + d.optString("worked")
            d.optBoolean("done") -> d.optString("worked")
            d.str("clock_in") != null -> if (d.optString("worked").isBlank()) "in progress" else d.optString("worked") + " so far"
            else -> "-"
        }
        top.addView(TextView(activity).apply {
            text = worked
            setTextColor(if (d.optBoolean("done")) colors.text else colors.dim)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(top)
        if (!d.optBoolean("holiday") && !d.optBoolean("empty")) {
            val lunch = when {
                d.str("lunch_out") != null && d.str("lunch_in") != null -> "Lunch ${d.str("lunch_out")} - ${d.str("lunch_in")}"
                d.str("lunch_out") != null -> "Lunch from ${d.str("lunch_out")}"
                else -> "No lunch yet"
            }
            val out = d.str("clock_out")?.let { "Out $it" }
                ?: d.str("suggested_out")?.let { "Clock out at $it" } ?: ""
            card.addView(TextView(activity).apply {
                text = listOfNotNull(d.str("clock_in")?.let { "In $it" }, lunch).joinToString("    ")
                setTextColor(colors.text)
                textSize = 14f
                setPadding(0, dp(4), 0, 0)
            })
            if (out.isNotBlank()) {
                card.addView(TextView(activity).apply {
                    text = out
                    setTextColor(if (d.str("clock_out") == null) colors.accent else colors.text)
                    textSize = 14f
                })
            }
        }
        val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        params.setMargins(0, dp(4), 0, dp(4))
        card.layoutParams = params
        return card
    }

    /** Tap a day: change its times, mark it a paid holiday, or delete it. */
    private fun edit(d: JSONObject) {
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val fields = listOf("clock_in" to "Clock in", "lunch_out" to "Lunch out", "lunch_in" to "Lunch in", "clock_out" to "Clock out")
        val inputs = mutableMapOf<String, EditText>()
        for ((key, label) in fields) {
            form.addView(TextView(activity).apply { text = label; textSize = 13f })
            val input = EditText(activity).apply {
                hint = "e.g. 8:50 AM (empty = none)"
                setText(d.str(key) ?: "")
                inputType = InputType.TYPE_CLASS_TEXT
            }
            inputs[key] = input
            form.addView(input)
        }
        val holiday = CheckBox(activity).apply {
            text = "Paid holiday (8 hours)"
            isChecked = d.optBoolean("holiday")
        }
        form.addView(holiday)
        AlertDialog.Builder(activity)
            .setTitle(d.optString("label"))
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                val body = JSONObject().put("date", d.optString("date"))
                if (holiday.isChecked) {
                    body.put("holiday", true)
                } else {
                    body.put("holiday", false)
                    for ((key, input) in inputs) body.put(key, input.text.toString().trim().ifBlank { "-" })
                }
                save(body, "Saved ${d.optString("label")}")
            }
            .setNeutralButton("Delete day") { _, _ -> confirmDelete(d) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(d: JSONObject) {
        AlertDialog.Builder(activity)
            .setMessage("Delete everything for ${d.optString("label")}?")
            .setPositiveButton("Delete") { _, _ ->
                Thread {
                    val result = runCatching { client().deleteDay(d.optString("date")) }
                    ui.post {
                        result.onSuccess { show(it) }
                            .onFailure { Toast.makeText(activity, "Not deleted: ${it.message}", Toast.LENGTH_LONG).show() }
                    }
                }.start()
            }
            .setNegativeButton("Keep", null)
            .show()
    }
}
