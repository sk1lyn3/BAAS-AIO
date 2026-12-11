package moe.baas.aio

import org.json.JSONObject

/** Core-owned student drops and a reversible stage selection over the existing config string. */
object HardStages {
    private val stage = Regex("[1-9][0-9]*-[1-3]")
    private val configured = Regex("""\s*([0-9]+)\s*-\s*([1-3])\s*-\s*(?:max|[0-9]+)\s*""")

    fun read(text: String): Map<String, List<String>> {
        val rows = JSONObject(text)
        val seen = mutableSetOf<String>()
        return rows.keys().asSequence().associateWith { id ->
            require(id.matches(Regex("[0-9]+"))) { "Invalid student ID: $id" }
            val values = rows.getJSONArray(id)
            (0 until values.length()).map { values.getString(it) }.onEach {
                require(stage.matches(it) && seen.add(it)) { "Invalid or duplicate hard stage: $it" }
            }
        }
    }

    private fun key(token: String): String? = configured.matchEntire(token)?.let { match ->
        match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }?.let { "$it-${match.groupValues[2]}" }
    }

    fun selected(existing: String): List<String> =
        existing.split(',', '，', '\n').mapNotNull(::key).distinct()

    fun update(existing: String, selection: List<String>): String {
        val chosen = selection.distinct()
        require(chosen.all(stage::matches)) { "Invalid selected hard stage" }
        if (chosen == selected(existing)) return existing
        val wanted = chosen.toSet()
        val seen = mutableSetOf<String>()
        val retained = existing.split(',', '，', '\n').filter { it.isNotBlank() }.filter { token ->
            val id = key(token)
            if (id == null) true // Keep unsupported manual text for the direct editor.
            else (id in wanted).also { if (it) seen.add(id) }
        }
        val additions = chosen.filter { seen.add(it) }.map { "$it-3" }
        return (retained + additions).joinToString(",")
    }
}
