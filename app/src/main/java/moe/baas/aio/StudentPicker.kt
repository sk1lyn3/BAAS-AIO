package moe.baas.aio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.FrameLayout
import org.json.JSONArray
import kotlin.concurrent.thread

/** Student selection shares one dialog; each caller converts the chosen IDs to its own config. */
object StudentPicker {
    private data class Entry(val key: String, val saved: String?, val student: StudentCatalog.Student?)
    private class Selection<T>(val picker: TilePicker.Handle, val read: () -> T)

    fun show(context: Context, title: String, value: JSONArray,
             onManual: () -> Unit, onDone: (JSONArray) -> Unit) =
        showPicker(context, title, value.length(), onManual, onDone) { buildLoaded(context, value, it) }

    /** One card per stage; the student's names remain searchable even when shared by several stages. */
    fun showHard(context: Context, title: String, value: String,
                 onManual: () -> Unit, onDone: (String) -> Unit) {
        val initial = HardStages.selected(value)
        val selectedStages = initial.toSet()
        showPicker(context, title, initial.size, onManual, onDone, hard = true) { catalog ->
            val stages = catalog.hardStudentsByStage
            if (stages.isEmpty()) null else {
                // Preserve the original plan order; also expose configured stages missing from the drop data.
                val locations = initial + stages.keys.filter { it !in selectedStages }
                val items = locations.map { location ->
                    stages[location]?.let { tile(context, it).copy(label = location, caption = it.name, tag = location) }
                        ?: TileItem(location, tag = location,
                            image = context.getDrawable(R.drawable.student_placeholder), searchText = location)
                }
                val picker = TilePicker.build(context, items,
                    BooleanArray(items.size) { locations[it] in selectedStages }, options(context, hard = true))
                Selection(picker) { HardStages.update(value, picker.indices().map { locations[it] }) }
            }
        }
    }

    private fun <T> showPicker(context: Context, title: String, loadingCount: Int,
                              onManual: () -> Unit, onDone: (T) -> Unit, hard: Boolean = false,
                              build: (StudentCatalog) -> Selection<T>?) {
        val cached = StudentCatalog.loaded()
        var selection = cached?.let(build)
        if (cached != null && selection == null) { onManual(); return }
        val content = FrameLayout(context).apply {
            val picker = selection?.picker ?: TilePicker.build(context, emptyList(), BooleanArray(0),
                options(context, loadingCount = loadingCount, hard = hard))
            addView(inset(context, picker))
        }
        val dialog = UiTheme.dialog(context).setTitle(title).setView(content)
            .setNeutralButton(R.string.student_manual_input) { _, _ -> onManual() }
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok) { _, _ -> selection?.let { onDone(it.read()) } }
            .show()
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
                    onManual()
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

    private fun options(context: Context, loadingCount: Int? = null, hard: Boolean = false) = TilePicker.Options(
        columns = 4, maxSelect = 256, bulkActions = false, orderedSelection = !hard,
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
