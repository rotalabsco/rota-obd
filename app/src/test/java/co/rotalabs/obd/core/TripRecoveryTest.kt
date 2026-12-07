package co.rotalabs.obd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripRecoveryTest {
    private val t0 = 1796659414000L

    private fun line(tMs: Long, kind: String, extra: Map<String, Any?> = emptyMap()) =
        Json.obj(mapOf("t_ms" to tMs, "ts" to t0 + tMs, "kind" to kind) + extra)

    private fun start(tMs: Long, step: String = "viagem") = line(tMs, "coleta", mapOf("event" to "inicio", "step" to step, "title" to "x"))
    private fun end(tMs: Long, step: String = "viagem") = line(tMs, "coleta", mapOf("event" to "fim", "step" to step, "status" to "gravado"))
    private fun rpm(tMs: Long, v: Double) = line(tMs, "pid", mapOf("mod" to "7E0", "req" to "010C", "status" to "ok", "resp" to "410C0A28", "value" to v))
    private fun lid(tMs: Long) = line(tMs, "lid_watch", mapOf("mod" to "7E1", "req" to "2108", "status" to "ok", "resp" to "610800004000"))

    private val unfinished = listOf(
        line(5, "session", mapOf("device" to "IOS-Vlink")),
        rpm(1_000, 700.0),
        start(2_000),
        rpm(3_000, 650.0),
        lid(4_000),
        line(5_000, "pid", mapOf("mod" to "7E0", "req" to "012F", "status" to "no_data", "value" to null)),
        line(6_000, "vehicle_info", mapOf("mod" to "7E0", "req" to "0902", "status" to "ok", "resp" to "490201")),
        rpm(902_000, 1500.0),
    )

    @Test
    fun achaViagemSemFim() {
        val open = TripRecovery.open(unfinished.asSequence())
        assertNotNull(open)
        assertEquals(2, open!!.startLine)
        assertEquals(t0 + 2_000, open.startTs)
        assertEquals(t0 + 902_000, open.lastTs)
        assertEquals(900_000L, open.durationMs)
        assertTrue(open.recorded)
    }

    @Test
    fun viagemComFimNaoEReaberta() {
        assertNull(TripRecovery.open((unfinished + end(903_000)).asSequence()))
        // Duas viagens na mesma sessão: vale a última.
        val again = unfinished + end(903_000) + start(910_000) + rpm(915_000, 800.0)
        val open = TripRecovery.open(again.asSequence())!!
        assertEquals(9, open.startLine)
        assertFalse(open.recorded)
        assertEquals("interrompido", TripRecovery.status(open))
    }

    @Test
    fun outroPassoAbertoNaoConta() {
        assertNull(TripRecovery.open(listOf(start(1_000, "d1-ignicao"), rpm(2_000, 0.0)).asSequence()))
    }

    @Test
    fun linhaCortadaNoFimEIgnorada() {
        val cut = unfinished + rpm(905_000, 1400.0).dropLast(9)
        val open = TripRecovery.open(cut.asSequence())!!
        assertEquals(t0 + 902_000, open.lastTs)
        assertEquals(3, TripRecovery.samples(cut.asSequence(), open).size)
    }

    @Test
    fun leiturasContamDoComecoDaViagemESoAsQueOEnvioAceita() {
        val open = TripRecovery.open(unfinished.asSequence())!!
        val samples = TripRecovery.samples(unfinished.asSequence(), open)
        // Rotação antes do início, leitura sem resposta e dados do veículo (serviço 09) ficam de fora.
        assertEquals(3, samples.size)
        val id = Contribution.Identity("11111111-2222-3333-4444-555555555555", "segredo-de-teste-bem-comprido")
        val parts = Contribution.trip(
            id, Contribution.Consent(true, true, Contribution.TERM, "2026-12-05"), "2026-12-07",
            Contribution.App("1.0.2", 41, "10", "central"), null, Vehicle(), samples, open.durationMs / 1000, "0011223344556677",
        )
        val json = Contribution.json(parts.single())
        assertTrue(json.contains("\"t\":[1000,900000]"))
        assertTrue(json.contains("\"duracaoS\":900"))
        assertFalse(json.contains("0902"))
    }

    @Test
    fun marcadorDeFimFechaAViagem() {
        val open = TripRecovery.open(unfinished.asSequence())!!
        val closed = unfinished + TripRecovery.endMarker(open)
        assertNull(TripRecovery.open(closed.asSequence()))
        val mk = ExportLayout.marker(closed.last())!!
        assertEquals("gravado", mk.status)
        assertEquals(t0 + 902_000, mk.ts)
    }
}
