package co.rotalabs.obd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendStatusTest {
    private val at: (Long) -> String = { "07/12 às 14:05" }

    @Test
    fun dadosDoCarro() {
        assertEquals("Dados do carro: ainda não enviados. Falta uma Descoberta completa.", SendStatus().basicLine(at))
        assertEquals("Dados do carro: na fila, esperando a internet.", SendStatus(basicQueued = 1).basicLine(at))
        assertEquals("Dados do carro: enviados em 07/12 às 14:05.", SendStatus(basicSentAt = 1L).basicLine(at))
        assertTrue(SendStatus(basicQueued = 1, basicSentAt = 1L).basicLine(at).contains("o anterior saiu em 07/12 às 14:05"))
    }

    @Test
    fun viagens() {
        assertEquals("Viagens: envio desligado.", SendStatus(tripQueued = 3).tripLine(false, at))
        assertEquals("Viagens: 1 parte na fila, esperando a internet.", SendStatus(tripQueued = 1).tripLine(true, at))
        assertEquals("Viagens: 5 partes na fila, esperando a internet.", SendStatus(tripQueued = 5, tripSentAt = 1L).tripLine(true, at))
        assertEquals("Viagens: última enviada em 07/12 às 14:05.", SendStatus(tripSentAt = 1L).tripLine(true, at))
        assertTrue(SendStatus().tripLine(true, at).startsWith("Viagens: nenhuma enviada ainda."))
    }

    @Test
    fun filaPorTipoEProblema() {
        val names = listOf("1796661214614-viagem-b204cab8d47dc304.json.gz", "1796661214615-viagem-0e1d07b054a8a6f5.json.gz", "1796661200000-basico-aaaa.json.gz")
        assertEquals(2, SendStatus.queued(names, Contribution.TYPE_TRIP))
        assertEquals(1, SendStatus.queued(names, Contribution.TYPE_BASIC))
        assertNull(SendStatus.problem(201, "14:05"))
        assertTrue(SendStatus.problem(null, "14:05")!!.startsWith("Sem internet"))
        assertTrue(SendStatus.problem(429, "14:05")!!.contains("fica na fila"))
        assertTrue(SendStatus.problem(400, "14:05")!!.contains("descartado"))
    }
}
