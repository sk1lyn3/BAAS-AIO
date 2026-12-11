package moe.baas.aio

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** One Core-owned roster, shared by student pickers; no network or Python startup. */
class StudentCatalog private constructor(val students: List<Student>, hardStages: Map<String, List<String>>) {
    enum class AttackType(val key: String, val label: Int, val color: Int) {
        EXPLOSION("Explosion", R.string.attribute_burst, Color.rgb(185, 48, 52)),
        PIERCE("Pierce", R.string.attribute_pierce, Color.rgb(204, 148, 28)),
        MYSTIC("Mystic", R.string.attribute_mystic, Color.rgb(38, 122, 198)),
        SONIC("Sonic", R.string.attribute_shock, Color.rgb(142, 82, 188)),
    }

    data class Student(val id: String, val name: String, val lessonId: String,
                       val names: List<String>, val image: Drawable?, val attackType: AttackType?) {
        val accent: Int? get() = attackType?.color
        val searchTerms: List<String> = (listOf(id, name) + names)
            .map(::normalize).filter { it.isNotEmpty() }.distinct()
    }

    val byId = students.associateBy { it.id }
    private val names = mutableMapOf<String, MutableSet<String>>().apply {
        students.forEach { student -> student.searchTerms.forEach { name ->
            getOrPut(name) { linkedSetOf() }.add(student.lessonId)
        } }
    }
    val lessonStudents = students.filter { it.id == it.lessonId }
    val lessonById = lessonStudents.associateBy { it.id }
    val hardStudentsByStage: Map<String, Student?> = hardStages.flatMap { (id, stages) ->
        stages.map { it to byId[id] }
    }.toMap().toSortedMap(compareBy<String>(
        { it.substringBefore('-').toLongOrNull() ?: Long.MAX_VALUE }, { it.substringAfter('-').toInt() }))

    fun resolveLesson(value: String): String? = byId[value]?.lessonId
        ?: names[normalize(value)]?.singleOrNull()

    companion object {
        @Volatile private var cached: StudentCatalog? = null

        fun loaded(): StudentCatalog? = cached

        fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

        @Synchronized
        fun load(context: Context): StudentCatalog? {
            cached?.let { return it }
            val source = CoreData.source(context)
            val file = File(source, "core/data/students.json")
            if (!file.isFile) return null
            val sourcePath = source.canonicalPath + File.separator
            val rows = JSONObject(file.readText()).getJSONObject("students")
            val students = rows.keys().asSequence().toList().sortedBy { it.toLong() }.map { id ->
                val row = rows.getJSONObject(id)
                val aliases = row.optJSONArray("aliases")
                val names = listOf(id, row.getString("name"), row.optString("jp_name"),
                    row.optString("en_name"), row.optString("dev_name")) +
                    (0 until (aliases?.length() ?: 0)).map { aliases!!.getString(it) }
                val portrait = row.optString("portrait").takeIf { it.isNotEmpty() }
                    ?.let { File(source, it).canonicalFile }
                    ?.takeIf { it.path.startsWith(sourcePath) && it.isFile }
                val bitmap = portrait?.let { BitmapFactory.decodeFile(it.path) }
                val attackType = AttackType.entries.find { it.key == row.optString("bullet_type") }
                Student(id, row.getString("name"), row.optString("lesson_id", id),
                    names.filter { it.isNotEmpty() }, bitmap?.let { BitmapDrawable(context.resources, it) }, attackType)
            }
            val hardFile = File(source, "core/data/hard_stages.json")
            val hardStages = if (!hardFile.isFile) emptyMap() else runCatching {
                HardStages.read(hardFile.readText())
            }.getOrElse {
                Log.w("StudentCatalog", "Hard stage data unavailable", it)
                emptyMap()
            }
            return StudentCatalog(students, hardStages).also { cached = it }
        }
    }
}
