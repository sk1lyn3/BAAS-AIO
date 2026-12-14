package moe.baas.aio

/** Keep each token intact, including duplicate stages and text only the direct editor understands. */
internal data class SweepStep(
    val stage: String?, val count: String, val raw: String = "$stage-$count",
    val fixedCount: String = if (count == "max") "1" else count
) {
    companion object {
        private val pattern = Regex("""\s*([0-9]+)\s*-\s*([1-5])\s*-\s*(max|[0-9]+)\s*""")

        fun parse(token: String, lastMission: Int = 5): SweepStep {
            val fields = pattern.matchEntire(token)?.groupValues
            val area = fields?.get(1)?.toIntOrNull()
            return if (area != null && area > 0 && fields[2].toInt() <= lastMission)
                SweepStep("$area-${fields[2]}", fields[3], token)
            else SweepStep(null, "", token)
        }
    }
}
