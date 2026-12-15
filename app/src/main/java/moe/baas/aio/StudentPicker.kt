package moe.baas.aio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.json.JSONArray
import kotlin.concurrent.thread

/** Student selection shares one dialog; each caller converts the chosen IDs to its own config. */
object StudentPicker {
    private data class Entry(val key: String, val saved: String?, val student: StudentCatalog.Student?)
    private class Selection<T>(val picker: TilePicker.Handle, val read: () -> T)

    fun show(context: Context, title: String, value: JSONArray,
             onManual: () -> Unit, onDone: (JSONArray) -> Unit) =
        showPicker(context, title, value.length(), { onManual() }, onDone) { buildLoaded(context, value, it) }

    /** One card per stage; the student's names remain searchable even when shared by several stages. */
    fun showHard(context: Context, title: String, value: String,
                 onManual: (String) -> Unit, onDone: (String) -> Unit) {
        val runs = HardStages.counts(value).toMutableMap()
        val initial = runs.keys.toList()
        showPicker(context, title, initial.size, { onManual(it ?: value) }, onDone, hard = true) { catalog ->
            val stages = catalog.hardStudentsByStage
            if (stages.isEmpty()) null else {
                // Preserve the original plan order; also expose configured stages missing from the drop data.
                val locations = initial + stages.keys.filter { it !in runs }
                val items = locations.map { location ->
                    stages[location]?.let { tile(context, it).copy(label = location, caption = it.name, tag = location) }
                        ?: TileItem(location, tag = location,
                            image = context.getDrawable(R.drawable.student_placeholder), searchText = location)
                }
                val picker = TilePicker.build(context, items, BooleanArray(items.size) { it < initial.size },
                    options(context, hard = true) { index -> stageCount(context, locations[index], runs) })
                Selection(picker) { HardStages.update(value, picker.indices().map { locations[it] }, runs) }
            }
        }
    }

    private fun <T> showPicker(context: Context, title: String, loadingCount: Int,
                              onManual: (T?) -> Unit, onDone: (T) -> Unit, hard: Boolean = false,
                              build: (StudentCatalog) -> Selection<T>?) {
        val cached = StudentCatalog.loaded()
        var selection = cached?.let(build)
        if (cached != null && selection == null) { onManual(null); return }
        val dialog = UiTheme.dialog(context).setTitle(title)
            .setNeutralButton(R.string.student_manual_input) { _, _ -> onManual(selection?.read?.invoke()) }
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok) { _, _ -> selection?.let { onDone(it.read()) } }
            .create()
        fun fitWindow(config: Configuration) {
            // The system dialog can cap its content width before the grid is measured.
            val width = if (config.orientation == Configuration.ORIENTATION_LANDSCAPE)
                UiTheme.dp(context, minOf(config.screenWidthDp, 584)) else WRAP_CONTENT
            dialog.window?.setLayout(width, WRAP_CONTENT)
        }
        val content = object : FrameLayout(context) {
            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                fitWindow(newConfig)
            }
        }.apply {
            val picker = selection?.picker ?: TilePicker.build(context, emptyList(), BooleanArray(0),
                options(context, loadingCount = loadingCount, hard = hard))
            addView(inset(context, picker))
        }
        dialog.setView(content)
        fitWindow(context.resources.configuration)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = selection != null
        if (cached != null) return
        thread(name = "baas-student-picker") {
            val result = runCatching { StudentCatalog.load(context.applicationContext) }
            Handler(Looper.getMainLooper()).post {
                if (!dialog.isShowing || (context as? Activity)?.isDestroyed == true) return@post
                val ready = result.getOrNull()?.let(build)
                if (ready == null) {
                    result.exceptionOrNull()?.let { Log.w("StudentPicker", "Student catalog unavailable", it) }
                    dialog.dismiss()
                    onManual(null)
                } else {
                    selection = ready
                    content.removeAllViews()
                    content.addView(inset(context, ready.picker))
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                        isEnabled = true
                        UiTheme.styleButton(this, primary = true)
                    }
                }
            }
        }
    }

    private fun stageCount(context: Context, stage: String, runs: MutableMap<String, Int>): View {
        val bar = UiTheme.row(context, Gravity.CENTER_VERTICAL).apply {
            background = UiTheme.background(context, UiTheme.pale, 14).apply {
                setStroke(UiTheme.dp(context, 1), UiTheme.border)
            }
            clipToOutline = true
        }
        fun cell(text: String, size: Float, weight: Float) = UiTheme.text(context, text, size, UiTheme.blue).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            includeFontPadding = false
            bar.addView(this, LinearLayout.LayoutParams(0, -1, weight))
        }
        val minus = cell("−", 18f, 1f)
        val value = cell("", 13f, .65f).apply { setTextColor(UiTheme.navy) }
        val plus = cell("+", 18f, 1f)
        fun render() {
            val count = runs[stage] ?: HardStages.MAX_RUNS
            value.text = count.toString()
            minus.isEnabled = count > 1
            plus.isEnabled = count < HardStages.MAX_RUNS
            minus.alpha = if (minus.isEnabled) 1f else .3f
            plus.alpha = if (plus.isEnabled) 1f else .3f
        }
        fun bind(button: View, delta: Int, description: Int) {
            button.contentDescription = context.getString(description, "$stage 扫荡次数")
            button.background = UiTheme.quietRipple(context, radius = 14)
            button.setOnClickListener {
                runs[stage] = ((runs[stage] ?: HardStages.MAX_RUNS) + delta).coerceIn(1, HardStages.MAX_RUNS)
                render()
            }
        }
        bind(minus, -1, R.string.accessibility_decrease)
        bind(plus, 1, R.string.accessibility_increase)
        render()
        return bar
    }

    private fun options(context: Context, loadingCount: Int? = null, hard: Boolean = false,
                        footer: ((Int) -> View)? = null) = TilePicker.Options(
        columns = 4, maxSelect = 256, bulkActions = false, orderedSelection = !hard, selectedFooter = footer,
        imageAspectRatio = 404f / 456f,
        searchHint = context.getString(if (hard) R.string.hard_stage_search_hint else R.string.student_search_hint),
        normalizeSearch = StudentCatalog::normalize, keepSelectedVisible = true,
        filters = listOf(TilePicker.Filter(null, context.getString(R.string.filter_all))) +
            StudentCatalog.AttackType.entries.map { TilePicker.Filter(it.key, context.getString(it.label), it.color) },
        summary = { context.getString(if (hard) R.string.hard_stage_count else R.string.student_count, loadingCount ?: it.size) },
        loadingText = loadingCount?.let { context.getString(R.string.student_loading) })

    private fun inset(context: Context, picker: TilePicker.Handle) = picker.view.apply {
        setPadding(UiTheme.dp(context, 12), UiTheme.dp(context, 10), UiTheme.dp(context, 12), 0)
    }

    private fun tile(context: Context, student: StudentCatalog.Student) =
        TileItem(student.name, tag = student.id,
            image = student.image ?: context.getDrawable(R.drawable.student_placeholder),
            normalizedSearchTerms = student.searchTerms,
            accentColor = student.accent, filterKey = student.attackType?.key)

    private fun buildLoaded(context: Context, value: JSONArray, catalog: StudentCatalog): Selection<JSONArray> {
        val students = catalog.lessonById
        val initial = linkedMapOf<String, Entry>()
        for (index in 0 until value.length()) {
            val saved = value.getString(index)
            val id = catalog.resolveLesson(saved)
            val student = id?.let { students[it] }
            val key = student?.id ?: "unknown:$saved"
            initial.putIfAbsent(key, Entry(key, saved, student))
        }
        // Existing priorities stay first; new selections are appended in tap order.
        val entries = initial.values.toList() + catalog.lessonStudents
            .filter { it.id !in initial }.map { Entry(it.id, null, it) }
        val items = entries.map { entry ->
            entry.student?.let { tile(context, it) } ?: TileItem(entry.saved.orEmpty(), tag = entry.key,
                image = context.getDrawable(R.drawable.student_placeholder), searchText = entry.saved.orEmpty())
        }
        val selected = BooleanArray(entries.size) { it < initial.size }
        val handle = TilePicker.build(context, items, selected, options(context))
        return Selection(handle) {
            val chosen = handle.indices().map { entries[it] }
            // Merely opening the picker must not rewrite existing aliases or duplicates.
            if (chosen.map { it.key } == initial.keys.toList()) JSONArray(value.toString())
                else JSONArray(chosen.map { it.saved ?: it.key })
        }
    }
}
