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

/** Ordered lesson preferences over the common image/search tile picker. */
object StudentPicker {
    private data class Entry(val key: String, val saved: String?, val student: StudentCatalog.Student?)
    private class Selection(val picker: TilePicker.Handle, val read: () -> JSONArray)

    fun show(context: Context, title: String, value: JSONArray,
             onManual: () -> Unit, onDone: (JSONArray) -> Unit) {
        val cached = StudentCatalog.loaded()
        var selection = cached?.let { buildLoaded(context, value, it) }
        val content = FrameLayout(context).apply {
            val picker = selection?.picker ?: TilePicker.build(context, emptyList(), BooleanArray(0),
                options(context, loadingCount = value.length()))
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
                val catalog = result.getOrNull()
                if (catalog == null) {
                    result.exceptionOrNull()?.let { Log.w("StudentPicker", "Student catalog unavailable", it) }
                    dialog.dismiss()
                    onManual()
                } else {
                    val ready = buildLoaded(context, value, catalog)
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

    private fun options(context: Context, loadingCount: Int? = null) = TilePicker.Options(
        columns = 4, maxSelect = 256, bulkActions = false, orderedSelection = true,
        imageAspectRatio = 404f / 456f, searchHint = context.getString(R.string.student_search_hint),
        normalizeSearch = StudentCatalog::normalize, keepSelectedVisible = true,
        filters = listOf(TilePicker.Filter(null, context.getString(R.string.filter_all))) +
            StudentCatalog.AttackType.entries.map { TilePicker.Filter(it.key, context.getString(it.label), it.color) },
        summary = { context.getString(R.string.student_count, loadingCount ?: it.size) },
        loadingText = loadingCount?.let { context.getString(R.string.student_loading) })

    private fun inset(context: Context, picker: TilePicker.Handle) = picker.view.apply {
        setPadding(UiTheme.dp(context, 12), UiTheme.dp(context, 10), UiTheme.dp(context, 12), 0)
    }

    private fun buildLoaded(context: Context, value: JSONArray, catalog: StudentCatalog): Selection {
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
        val placeholder = context.getDrawable(R.drawable.student_placeholder)
        val items = entries.map { entry ->
            val label = entry.student?.name ?: entry.saved.orEmpty()
            TileItem(label, tag = entry.key,
                image = entry.student?.image ?: placeholder,
                searchText = entry.saved.orEmpty(), normalizedSearchTerms = entry.student?.searchTerms,
                accentColor = entry.student?.accent, filterKey = entry.student?.attackType?.key)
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
