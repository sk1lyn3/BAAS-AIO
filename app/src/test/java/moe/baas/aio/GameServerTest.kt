package moe.baas.aio

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.temporal.ChronoUnit.DAYS

class GameServerTest {
    @Test fun postponeUsesTheNextResetInBeijingTime() {
        val three = Instant.parse("2026-12-30T19:00:00Z") // Dec 31, 03:00 in Beijing
        for (server in GameServer.androidServers) {
            val reset = if (server == "官服" || server == "B服") three.plusSeconds(3600) else three
            assertEquals(server, reset, GameServer.nextDailyReset(server, reset.minusMillis(1)))
            assertEquals(server, reset.plus(1, DAYS), GameServer.nextDailyReset(server, reset))
            assertEquals(server, reset.plus(1, DAYS), GameServer.nextDailyReset(server, reset.plusMillis(1)))
        }
    }
}
