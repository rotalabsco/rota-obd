package co.rotalabs.obd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContributionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val id = Contribution.Identity("3f2b8c1e-7a4d-4e9b-9c1f-5d6a7b8c9d0e", "segredo-de-teste-com-mais-de-vinte-caracteres")
    private val consent = Contribution.Consent(basic = true, trips = true, term = Contribution.TERM, acceptedOn = "2026-12-05")
    private val app = Contribution.App("1.0.1", 36, "14", "samsung SM-A546E")
    private val adapter = AdapterInfo("ELM327 v1.5", "14.1V", "A6")
    private val vin = "93XSNKL1TGC123456"
    private val serialHex = "313233343536" // "123456" em ASCII

    private val car = Vehicle(
        name = "Pajero do João", vin = vin, calibration = "1860C985", plate = "ABC1D23", fuel = Fuels.DIESEL,
        make = "Mitsubishi", model = "Pajero Sport", year = 2016, engine = "2.4 diesel", displacementL = 2.4,
        transmission = "Automático", tankLiters = 68.0, initialOdometerKm = 152_340.0, ecuOdometerKm = 150_799.0,
    )

    private fun ok(hex: String) = ObdResult.Ok(hex.chunked(2).map { it.toInt(16) }.toIntArray())

    private val reports = listOf(
        Discovery.ModuleReport(
            module = Modules.ENGINE,
            supportedPids = listOf(0x04, 0x05, 0x0C, 0x0D),
            pidValues = mapOf(0x0C to 812.0, 0x05 to 88.0, 0x0D to null, 0x10 to Double.NaN),
            info = mapOf("VIN" to vin, "Calibração" to "1860C985", "CVN" to "A1B2C3D4", "Nome da ECU" to "ECM-EngineControl"),
            dtcs = listOf(
                Elm327.DtcRead(Modules.ENGINE, "03", listOf("P0401"), ok("4301040100")),
                Elm327.DtcRead(Modules.ENGINE, "07", emptyList(), ObdResult.NoData),
                Elm327.DtcRead(Modules.ENGINE, "0A", null, ObdResult.Timeout),
            ),
            lids = listOf(
                Discovery.Lid(Modules.ENGINE, 0x08, ok("6108AABBCCDD")),
                Discovery.Lid(Modules.ENGINE, 0x90, ok("6190" + vin.toByteArray().joinToString("") { "%02X".format(it) })),
                Discovery.Lid(Modules.ENGINE, 0x09, ObdResult.Negative(0x21, 0x12)),
            ),
        ),
    )

    private fun basic() = Contribution.basic(id, consent, "2026-12-06", app, adapter, car, FuelModel.DieselLoad(), 9.8, 10.4, reports)

    private fun trip(samples: Contribution.TripSamples) =
        Contribution.trip(id, consent, "2026-12-06", app, adapter, car, samples, 900, "0123456789abcdef")

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any>.obj(key: String) = this[key] as Map<String, Any>

    @Test
    fun basicoLevaSoOQueEstaNaLista() {
        val e = basic()
        assertEquals(
            setOf("v", "tipo", "instalacao", "termo", "aceitoEm", "enviadoEm", "segredoHash", "app", "adaptador", "carro", "consumo", "modulos"),
            e.keys,
        )
        assertEquals(
            setOf("marca", "modelo", "ano", "motor", "combustivel", "cilindradaL", "cambio", "calibracao", "ecu", "chassi11"),
            e.obj("carro").keys,
        )
        assertEquals(setOf("versao", "protocolo"), e.obj("adaptador").keys)
        assertEquals(mapOf("modo" to "diesel-perfil", "estimadoKmL" to 9.8, "tanqueKmL" to 10.4), e["consumo"])
        assertEquals(Contribution.sha256(id.secret.toByteArray()), e["segredoHash"])
    }

    @Test
    fun placaChassiCompletoENomeDoCarroNaoSaemDoAparelho() {
        val json = Contribution.json(basic())
        assertTrue(json.contains("\"chassi11\":\"93XSNKL1TGC\""))
        for (secret in listOf(vin, "123456", serialHex, "ABC1D23", "Pajero do João", "152340", "150799", "A1B2C3D4", id.secret, "14.1V")) {
            assertFalse("não pode sair: $secret", json.contains(secret))
        }
        assertFalse("o servidor recusa null", json.contains("null"))
    }

    @Test
    fun chassiRepetidoNaRespostaCruaPerdeONumeroDeSerie() {
        @Suppress("UNCHECKED_CAST")
        val lids = (basic()["modulos"] as List<Map<String, Any>>)[0].obj("lids")
        assertEquals(setOf("2108", "2190"), lids.keys)
        assertEquals("6108AABBCCDD", lids["2108"])
        val masked = lids["2190"] as String
        assertTrue(masked.startsWith("6190" + "93XSNKL1TGC".toByteArray().joinToString("") { "%02X".format(it) }))
        assertTrue(masked.endsWith("2A".repeat(6)))
        // Só casa em byte inteiro: a mesma sequência deslocada meio byte não é o chassi.
        assertEquals("A${serialHex}B0", Contribution.scrubVin("A${serialHex}B0", vin))
        assertEquals("AA${"2A".repeat(6)}", Contribution.scrubVin("aa$serialHex".lowercase(), vin))
        assertEquals("AABB", Contribution.scrubVin("AABB", ""))
    }

    @Test
    fun chassiQueOAppNaoConheceTambemPerdeONumeroDeSerie() {
        val vinHex = vin.toByteArray().joinToString("") { "%02X".format(it) }
        val masked = Contribution.scrubVin("6190FF${vinHex}00", "")
        assertFalse(masked.contains(serialHex))
        assertEquals("6190FF" + vinHex.take(22) + "2A".repeat(6) + "00", masked)
        assertEquals("no fim da resposta", "6190" + vinHex.take(22) + "2A".repeat(6), Contribution.scrubVin("6190$vinHex", null))
        // Sequência mais curta ou mais longa que 17 não é chassi: fica como está.
        assertEquals("FF" + vinHex.take(32) + "FF", Contribution.scrubVin("FF" + vinHex.take(32) + "FF", ""))
        assertEquals("FF" + vinHex + "41FF", Contribution.scrubVin("FF" + vinHex + "41FF", ""))
        // Carro sem chassi informado: o envio básico também sai sem o número de série.
        val e = Contribution.basic(id, consent, "2026-12-06", app, adapter, car.copy(vin = ""), null, null, null,
            listOf(Discovery.ModuleReport(Modules.ENGINE, emptyList(), emptyMap(), emptyMap(), emptyList(), listOf(Discovery.Lid(Modules.ENGINE, 0x90, ok("6190$vinHex"))))))
        assertFalse(Contribution.json(e).contains(serialHex))
    }

    @Test
    fun nenhumaParteDaViagemPassaDoLimiteDoServidor() {
        // 6667 + 6667 + 6666: fatiando cada série ao meio, uma metade ficaria com 10.001 leituras.
        val s = Contribution.TripSamples()
        repeat(6667) { s.addValue(it.toLong(), "7E0", "010C", 1.0) }
        repeat(6667) { s.addValue(it.toLong(), "7E0", "010D", 1.0) }
        repeat(6666) { s.addValue(it.toLong(), "7E0", "0105", 1.0) }
        val parts = trip(s)
        var total = 0
        for (p in parts) {
            @Suppress("UNCHECKED_CAST")
            val count = (p.obj("viagem")["series"] as List<Map<String, Any>>).sumOf { (it["t"] as List<*>).size }
            assertTrue("parte com $count leituras", count <= Contribution.MAX_SAMPLES)
            total += count
        }
        assertEquals(20_000, total)
        assertEquals(parts.size, parts[0].obj("viagem")["partes"])
    }

    @Test
    fun modulosLevamSoLeiturasBoasEFalhasLidas() {
        @Suppress("UNCHECKED_CAST")
        val m = (basic()["modulos"] as List<Map<String, Any>>)[0]
        assertEquals("7E0", m["id"])
        assertEquals(mapOf("0C" to 812.0, "05" to 88.0), m["leituras"])
        assertEquals(mapOf("03" to listOf("P0401"), "07" to emptyList<String>()), m["falhas"])
    }

    @Test
    fun carroSemDadosNaoInventaCampos() {
        val e = Contribution.basic(id, consent, "2026-12-06", app, null, Vehicle(fuel = "Querosene", year = 1800), null, null, Double.NaN, emptyList())
        assertEquals(emptyMap<String, Any>(), e["carro"])
        assertFalse(e.containsKey("adaptador"))
        assertEquals(mapOf("modo" to "nenhum"), e["consumo"])
        assertNull(Contribution.vin11("93X-ÇÃO"))
    }

    @Test
    fun viagemVaiEmColunasSemDataNemHora() {
        val s = Contribution.TripSamples()
        s.addValue(0, "7E0", "010C", 812.0)
        s.addValue(110, "7E0", "010C", 815.5)
        s.addHex(50, "7E1", "2108", "6108aabb")
        s.addValue(60, "7E0", "0902", 1.0) // serviço 09 devolve o chassi: não entra
        s.addValue(70, "7E0", "010D", Double.NaN)
        s.addValue(1_796_492_892_600, "7E0", "010C", 1.0) // hora do relógio no lugar do tempo da viagem
        val parts = trip(s)
        assertEquals(1, parts.size)
        assertFalse(parts[0].containsKey("modulos"))
        val v = parts[0].obj("viagem")
        assertEquals(setOf("id", "parte", "partes", "duracaoS", "series"), v.keys)
        assertEquals(
            listOf(
                mapOf("m" to "7E0", "r" to "010C", "t" to listOf(0, 110), "v" to listOf(812.0, 815.5)),
                mapOf("m" to "7E1", "r" to "2108", "t" to listOf(50), "h" to listOf("6108AABB")),
            ),
            v["series"],
        )
        assertTrue(trip(Contribution.TripSamples()).isEmpty())
    }

    @Test
    fun viagemLongaVaiEmPartesQueSomamTudo() {
        val s = Contribution.TripSamples()
        val n = 12_500
        repeat(n) { i ->
            s.addValue(i * 200L, "7E0", "010C", 800.0 + i % 50)
            s.addHex(i * 200L + 100, "7E1", "2108", "6108" + vin.toByteArray().joinToString("") { "%02X".format(it) })
        }
        val parts = trip(s)
        assertEquals(3, parts.size)
        var total = 0
        parts.forEachIndexed { k, p ->
            val v = p.obj("viagem")
            assertEquals(k + 1, v["parte"])
            assertEquals(3, v["partes"])
            @Suppress("UNCHECKED_CAST")
            val count = (v["series"] as List<Map<String, Any>>).sumOf { (it["t"] as List<*>).size }
            assertTrue(count <= Contribution.MAX_SAMPLES)
            total += count
            assertFalse(Contribution.json(p).contains(serialHex))
        }
        assertEquals(2 * n, total)
    }

    @Test
    fun coletaTemTetoDeAmostras() {
        val s = Contribution.TripSamples(limit = 3)
        repeat(10) { s.addValue(it.toLong(), "7E0", "010C", 1.0) }
        assertEquals(3, s.size)
    }

    @Test
    fun consentimentoSoValeParaOTermoAceito() {
        assertFalse(Contribution.Consent().sendsBasic)
        assertTrue(consent.sendsBasic && consent.sendsTrips)
        assertFalse("termo antigo: pergunta de novo antes de enviar", consent.copy(term = Contribution.TERM - 1).sendsBasic)
        assertFalse("viagem sem os dados do carro não vai", consent.copy(basic = false).sendsTrips)
    }

    @Test
    fun respostaDoServidorDecideOQueFicaNaFila() {
        assertEquals(Contribution.Outcome.SENT, Contribution.outcome(201))
        assertEquals(Contribution.Outcome.SENT, Contribution.outcome(200))
        for (code in listOf(null, 429, 500, 503, 408)) assertEquals(Contribution.Outcome.RETRY, Contribution.outcome(code))
        for (code in listOf(400, 401, 404, 409, 413, 415)) assertEquals(Contribution.Outcome.DROP, Contribution.outcome(code))
    }

    @Test
    fun filaNaoRepeteSoltaOsAntigosELimpaPorTipo() {
        val q = Contribution.Queue(tmp.newFolder("fila"), maxBytes = 4000)
        assertTrue(q.add("basico", "{\"a\":1}", 1))
        assertFalse(q.add("basico", "{\"a\":1}", 2))
        assertTrue(q.add("viagem", "{\"b\":2}", 3))
        assertEquals(listOf("basico", "viagem"), q.pending().map { it.name.split("-")[1] })
        q.clear("viagem")
        assertEquals(1, q.pending().size)
        // Cheia: entram os novos e saem os mais antigos.
        val big = (1..40).joinToString(",", "[", "]") { "\"${Contribution.sha256(byteArrayOf(it.toByte()))}\"" }
        repeat(4) { assertTrue(q.add("viagem", big + it, 10L + it)) }
        assertTrue(q.pending().sumOf { it.length() } <= 4000)
        assertTrue(q.pending().last().name.startsWith("%013d".format(13)))
        q.clear()
        assertTrue(q.pending().isEmpty())
    }

    @Test
    fun textoDoProximoEnvioTemOMesmoConteudoDoEnvio() {
        val e = basic()
        val shown = Contribution.readable(e)
        assertTrue(shown.contains("\n"))
        // Lido de volta, o texto mostrado é o mesmo JSON que sai do aparelho.
        assertEquals(MiniJson.parse(Contribution.json(e)), MiniJson.parse(shown))
    }

    /** Exemplos para o teste do servidor (`workers/obd-coleta/test/fixtures`, no repositório do site). */
    @Test
    fun gravaOsExemplosParaOTesteDoServidor() {
        val dir = File("build/exemplos-coleta").apply { mkdirs() }
        File(dir, "basico.json").writeText(Contribution.json(basic()))
        val s = Contribution.TripSamples()
        s.addValue(0, "7E0", "010C", 812.0)
        s.addValue(110, "7E0", "010C", 815.5)
        s.addHex(50, "7E1", "2108", "6108AABB")
        File(dir, "viagem.json").writeText(Contribution.json(trip(s)[0]))
        val minimal = Contribution.basic(id, consent, "2026-12-06", app, null, Vehicle(), null, null, null, emptyList())
        File(dir, "basico-minimo.json").writeText(Contribution.json(minimal))
    }
}
