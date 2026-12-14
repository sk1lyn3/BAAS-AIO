package moe.baas.aio

import org.json.JSONObject

/** Core-owned student drops and a reversible stage selection over the existing config string. */
object HardStages {
    private val stage = Regex("[1-9][0-9]*-[1-3]")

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

    const val MAX_RUNS = 3

    private fun parse(token: String) = SweepStep.parse(token, lastMission = 3)

    /** One control per stage, even when different stages drop the same student's Eleph. */
    fun counts(existing: String): Map<String, Int> = buildMap {
        for (token in existing.split(',', '，', '\n')) {
            val step = parse(token)
            val id = step.stage ?: continue
            val count = step.count.toIntOrNull()?.coerceIn(1, MAX_RUNS) ?: MAX_RUNS
            put(id, ((get(id) ?: 0) + count).coerceAtMost(MAX_RUNS))
        }
    }

    fun selected(existing: String) = counts(existing).keys.toList()

    fun update(existing: String, selection: List<String>, runs: Map<String, Int> = emptyMap()): String {
        val chosen = selection.distinct()
        require(chosen.all(stage::matches)) { "Invalid selected hard stage" }
        val original = counts(existing)
        val changed = runs.filter { (id, count) -> id in chosen && count != original[id] }
        require(changed.values.all { it in 1..MAX_RUNS }) { "Invalid hard stage count" }
        if (chosen == original.keys.toList() && changed.isEmpty()) return existing
        val wanted = chosen.toSet()
        val seen = mutableSetOf<String>()
        val retained = existing.split(',', '，', '\n').filter { it.isNotBlank() }.mapNotNull { token ->
            val id = parse(token).stage ?: return@mapNotNull token
            if (id !in wanted) return@mapNotNull null
            // Keep untouched manual entries (including max and duplicates) verbatim.
            val first = seen.add(id)
            val count = changed[id] ?: return@mapNotNull token
            if (first) "$id-$count" else null
        }
        val additions = chosen.filter { seen.add(it) }.map { "$it-${runs[it] ?: MAX_RUNS}" }
        return (retained + additions).joinToString(",")
    }
}
