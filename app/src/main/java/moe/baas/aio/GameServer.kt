package moe.baas.aio

import moe.baas.aio.companion.GamePackages
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset

/** Server names in profiles map to the CN / Global / JP keys of core's static tables. */
object GameServer {
    val androidPackages: Map<String, String> = mapOf(
        "官服" to GamePackages.CN,
        "B服" to GamePackages.BILIBILI,
        "日服" to GamePackages.JP,
        "国际服" to GamePackages.GLOBAL,
        "国际服青少年" to GamePackages.GLOBAL_TEEN,
        "韩国ONE" to GamePackages.GLOBAL_ONE,
    )
    val androidServers = androidPackages.keys.toList()

    val MODES = listOf("CN", "Global", "JP")
    fun mode(server: String) = when (server) { "日服", "日服PC端" -> "JP"; "官服", "B服" -> "CN"; else -> "Global" }

    fun nextDailyReset(server: String, now: Instant): Instant {
        val beijing = now.atOffset(ZoneOffset.ofHours(8))
        val hour = if (mode(server) == "CN") 4 else 3
        val today = beijing.with(LocalTime.of(hour, 0))
        return (if (beijing < today) today else today.plusDays(1)).toInstant()
    }
}
