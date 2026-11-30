package co.rotalabs.obd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripReportTest {
    @Test
    fun lambdaEstimado() {
        // Marcha lenta da sessão de 21/11/2026: MAF 15,3 g/s, carga 13,9%, 663 rpm → λ ≈ 3,4.
        assertEquals(3.4, TripReport.lambda(15.3, 13.9, 663.0)!!, 0.1)
        // Corte de injeção (carga 0): sem λ, nunca infinito.
        assertNull(TripReport.lambda(40.0, 0.0, 2000.0))
        assertNull(TripReport.lambda(null, 30.0, 2000.0))
        assertNull(TripReport.lambda(15.0, 13.0, 0.0))
    }

    @Test
    fun faixasCobremTudo() {
        assertEquals(TripReport.Band.STOPPED, TripReport.Band.of(0.0))
        assertEquals(TripReport.Band.CITY_SLOW, TripReport.Band.of(5.0))
        assertEquals(TripReport.Band.CITY, TripReport.Band.of(50.0))
        assertEquals(TripReport.Band.ROAD, TripReport.Band.of(94.0))
        assertEquals(TripReport.Band.CRUISE, TripReport.Band.of(110.0))
        assertEquals(TripReport.Band.FAST, TripReport.Band.of(140.0))
    }

    /** Uma volta de leituras como a da gravação: carga, rotação e velocidade antes, depois MAF e EGR. */
    private fun TripReport.Accumulator.round(t: Long, speed: Double, rpm: Double, load: Double, maf: Double, egr: Double, egrErr: Double) {
        add(t, 0x04, load)
        add(t + 100, 0x0D, speed)
        add(t + 200, 0x0C, rpm)
        add(t + 300, 0x10, maf)
        add(t + 400, 0x2C, egr)
        add(t + 500, 0x2D, egrErr)
    }

    @Test
    fun consumoPorFaixaESomaDeKmPorLitros() {
        val acc = TripReport.Accumulator()
        var t = 0L
        // 10 min a 50 km/h e 10 min a 110 km/h, uma volta por segundo.
        repeat(600) { acc.round(t, 50.0, 1500.0, 25.0, 45.0, 30.0, 4.0); t += 1000 }
        repeat(600) { acc.round(t, 110.0, 2000.0, 40.0, 90.0, 0.0, 0.0); t += 1000 }
        val city = acc.bands.getValue(TripReport.Band.CITY)
        val cruise = acc.bands.getValue(TripReport.Band.CRUISE)
        assertEquals(8.33, city.km, 0.1)
        assertEquals(18.33, cruise.km, 0.2)
        // Mesma conta do FuelEstimate: km/h ÷ L/h.
        assertEquals(50.0 / FuelEstimate.litersPerHour(25.0, 1500.0), city.kmPerLiter()!!, 0.05)
        assertEquals(110.0 / FuelEstimate.litersPerHour(40.0, 2000.0), cruise.kmPerLiter()!!, 0.05)
        assertEquals(TripReport.lambda(45.0, 25.0, 1500.0)!!, city.lambda()!!, 1e-9)
        // EGR aberta só na cidade; o erro só conta com ela aberta.
        assertEquals(30.0, city.egrSum / city.egrN, 1e-9)
        assertEquals(city.egrN, city.egrOpenN)
        assertEquals(4.0, city.egrErrAbsSum / city.egrErrN, 1e-9)
        assertEquals(0, cruise.egrOpenN)
        assertEquals(0, cruise.egrErrN)
    }

    @Test
    fun peNoFundoPedeLeiturasSuficientes() {
        val acc = TripReport.Accumulator()
        var t = 0L
        repeat(3) { acc.round(t, 60.0, 2500.0, 95.0, 150.0, 0.0, 0.0); t += 1000 }
        assertNull(acc.fullLoad())
        assertTrue(TripReport.text(acc).contains("Sem leituras suficientes (3 de 5)"))
        repeat(20) { acc.round(t, 60.0, 2500.0, 95.0, 150.0, 0.0, 0.0); t += 1000 }
        val (low, median) = acc.fullLoad()!!
        assertEquals(TripReport.lambda(150.0, 95.0, 2500.0)!!, median, 1e-9)
        assertTrue(low <= median)
    }

    @Test
    fun cortaIntervaloLongoEFormataRelatorio() {
        val acc = TripReport.Accumulator()
        acc.round(0, 50.0, 1500.0, 25.0, 45.0, 30.0, 4.0)
        // Conexão caiu 1 min: o intervalo não entra.
        acc.round(60_000, 50.0, 1500.0, 25.0, 45.0, 30.0, 4.0)
        assertEquals(0L, acc.totalMs)
        val text = TripReport.text(acc, appVersion = "0.0.0")
        assertTrue(text.contains("# Eficiência da viagem"))
        assertTrue(text.contains("Antes e depois de uma reprogramação"))
        assertTrue(text.contains("| 40–60 km/h |"))
        assertTrue(!text.contains("NaN") && !text.contains("Infinity"))
    }

    @Test
    fun turboComBarometricaDoMomento() {
        val acc = TripReport.Accumulator()
        // Subindo a serra: a barométrica cai de 100 para 90 kPa; o coletor acompanha, o turbo fica em 0,5 bar.
        acc.add(0, 0x0D, 50.0); acc.add(10, 0x33, 100.0); acc.add(20, 0x0B, 150.0)
        acc.add(1000, 0x0D, 50.0); acc.add(1010, 0x33, 90.0); acc.add(1020, 0x0B, 140.0)
        val b = acc.bands.getValue(TripReport.Band.CITY)
        assertEquals(50.0, b.boostSum / b.boostN, 1e-9)
        assertTrue(TripReport.text(acc).contains("0,50 bar"))
    }

    @Test
    fun fasesDaConducao() {
        assertEquals(TripReport.Phase.IDLE, TripReport.phase(0.0, 14.0, null))
        assertEquals(TripReport.Phase.FUEL_CUT, TripReport.phase(60.0, 0.0, -2.0))
        assertEquals(TripReport.Phase.ACCEL, TripReport.phase(45.0, 60.0, 2.0))
        assertEquals(TripReport.Phase.DECEL, TripReport.phase(45.0, 5.0, -1.5))
        assertEquals(TripReport.Phase.CRUISE, TripReport.phase(110.0, 40.0, 0.3))
        assertEquals(TripReport.Phase.CRUISE, TripReport.phase(110.0, 40.0, null))
    }

    @Test
    fun retomadaCruzeiroEPeSoltoComMarcha() {
        val acc = TripReport.Accumulator()
        var t = 0L
        var v = 40.0
        // Retomada de 40 a 60 km/h em 10 s, na 3ª.
        repeat(10) { acc.gear(t, 3); acc.round(t, v, 2200.0, 70.0, 80.0, 0.0, 0.0); v += 2.0; t += 1000 }
        // Cruzeiro a 55 km/h por 2 min, na 4ª.
        val samples = mutableListOf<TripReport.Sample>()
        repeat(120) {
            acc.gear(t, 4)
            acc.add(t, 0x04, 20.0); acc.add(t + 100, 0x0D, 55.0)
            acc.add(t + 200, 0x0C, 1350.0)?.let { samples += it }
            t += 1000
        }
        // Pé solto 10 s.
        repeat(10) { acc.round(t, v, 1300.0, 0.0, 40.0, 0.0, 0.0); v -= 2.0; t += 1000 }
        val accel = acc.phases.getValue(TripReport.Phase.ACCEL)
        val cruise = acc.cruiseByBand.getValue(TripReport.Band.CITY)
        assertTrue(accel.ms in 5_000L..11_000L)
        assertEquals(4, cruise.mainGear())
        // O 1º segundo da gravação ainda não tem variação de velocidade e conta como cruzeiro (com carga de retomada).
        assertEquals(55.0 / FuelEstimate.litersPerHour(20.0, 1350.0), cruise.kmPerLiter()!!, 0.7)
        assertTrue(acc.phases.getValue(TripReport.Phase.FUEL_CUT).ms >= 9_000L)
        assertEquals(0.0, acc.phases.getValue(TripReport.Phase.FUEL_CUT).liters, 0.0)
        assertEquals(setOf(3, 4), acc.gears.keys)
        // As linhas "consumo" da sessão saem daqui.
        assertTrue(samples.isNotEmpty() && samples.all { it.phase == TripReport.Phase.CRUISE && it.gear == 4 && it.kmPerLiter != null })
        val text = TripReport.text(acc)
        assertTrue(text.contains("## Para onde foi o diesel (por fase)"))
        assertTrue(text.contains("| 40–60 km/h |") && text.contains("| 4ª |"))
    }

    @Test
    fun peSoltoEmDComMotorEmLenta() {
        // Em D com o pé solto o motor volta à lenta com carga ~13%: embalado, não cruzeiro.
        assertEquals(TripReport.Phase.COAST, TripReport.phase(70.0, 13.0, -0.5, pedalPct = 0.0, rpm = 700.0))
        // Sem pedal: rotação perto da lenta andando.
        assertEquals(TripReport.Phase.COAST, TripReport.phase(70.0, 13.0, -0.5, pedalPct = null, rpm = 720.0))
        assertEquals(TripReport.Phase.CRUISE, TripReport.phase(70.0, 25.0, 0.0, pedalPct = 18.0, rpm = 1600.0))
    }

    @Test
    fun patinacaoDoConversorPorMarcha() {
        val acc = TripReport.Accumulator()
        var t = 0L
        // 4ª a 50 km/h: 40 leituras travado (1100 rpm = 22/km/h) e 60 patinando (1400 rpm).
        repeat(100) { i ->
            acc.gear(t, 4)
            acc.add(t, 0x04, 25.0); acc.add(t + 50, 0x49, 20.0); acc.add(t + 100, 0x0D, 50.0)
            acc.add(t + 200, 0x0C, if (i < 40) 1100.0 else 1400.0)
            t += 1000
        }
        // Pé solto em D: não entra na patinação (rotação abaixo da travada).
        repeat(30) { acc.gear(t, 4); acc.add(t, 0x04, 13.0); acc.add(t + 50, 0x49, 0.0); acc.add(t + 100, 0x0D, 50.0); acc.add(t + 200, 0x0C, 700.0); t += 1000 }
        val (low, median, above) = acc.slip(4)!!
        assertEquals(22.0, low, 0.01)
        assertEquals(28.0, median, 0.01)
        assertEquals(0.6, above, 0.02)
        assertTrue(acc.phases.getValue(TripReport.Phase.COAST).ms >= 29_000L)
        assertTrue(TripReport.text(acc).contains("| 4ª |"))
    }

    @Test
    fun codigosQueAparecemNaViagem() {
        val acc = TripReport.Accumulator()
        acc.dtcs(0, "03", emptyList())
        acc.dtcs(100, "07", emptyList())
        // Leitura que falhou não é "sem códigos".
        acc.dtcs(200_000, "07", null)
        acc.add(299_000, 0x0D, 95.0); acc.add(299_000, 0x04, 35.0); acc.add(299_000, 0x2C, 30.0); acc.add(299_000, 0x05, 88.0)
        acc.dtcs(300_000, "07", listOf("P2426"))
        acc.add(300_500, 0x0D, 95.0)
        acc.dtcs(600_000, "07", listOf("P2426"))
        assertEquals(1, acc.dtcsAppeared.size)
        val d = acc.dtcsAppeared.single()
        assertEquals("P2426", d.code)
        assertEquals(95.0, d.speedKmh!!, 0.0)
        assertEquals(30.0, d.egrPct!!, 0.0)
        val text = TripReport.text(acc)
        assertTrue(text.contains("No começo: nenhum"))
        assertTrue(text.contains("| P2426 | pendente | +5 min |"))
    }

    @Test
    fun motorFrioEAltitude() {
        val acc = TripReport.Accumulator()
        var t = 0L
        acc.add(t, 0x33, 100.0)
        repeat(60) { acc.add(t, 0x05, 50.0); acc.round(t, 50.0, 1500.0, 25.0, 45.0, 0.0, 0.0); t += 1000 }
        repeat(60) { acc.add(t, 0x05, 85.0); acc.round(t, 50.0, 1500.0, 25.0, 45.0, 30.0, 0.0); t += 1000 }
        acc.add(t, 0x33, 90.0)
        assertTrue(acc.cold.ms in 58_000L..60_000L)
        val text = TripReport.text(acc)
        assertTrue(text.contains("**Motor frio**"))
        assertTrue(text.contains("terminou ~83 m mais alto"))
    }

    @Test
    fun relatorioVazio() {
        val text = TripReport.text(TripReport.Accumulator())
        assertTrue(text.contains("Sem leituras de rotação, carga e velocidade suficientes"))
    }

    @Test
    fun leSessaoGravada() {
        val lines = sequenceOf(
            """{"t_ms":0,"ts":1,"kind":"pid","mod":"7E0","req":"0104","status":"ok","resp":"410423","name":"Carga","unit":"%","value":13.9}""",
            """{"t_ms":100,"ts":1,"kind":"pid","mod":"7E0","req":"010D","status":"ok","resp":"410D00","name":"Velocidade","unit":"km/h","value":0}""",
            """{"t_ms":200,"ts":1,"kind":"pid","mod":"7E0","req":"010C","status":"ok","resp":"410C0A5C","name":"Rotação","unit":"rpm","value":663}""",
            """{"t_ms":300,"ts":1,"kind":"pid","mod":"7E0","req":"0110","status":"ok","resp":"411005FA","name":"MAF","unit":"g/s","value":15.3}""",
            """{"t_ms":400,"ts":1,"kind":"pid","mod":"7E0","req":"0110","status":"no_data"}""",
            """{"t_ms":500,"ts":1,"kind":"pid","mod":"7E1","req":"0110","status":"ok","value":99}""",
            """{"t_ms":600,"ts":1,"kind":"lid_watch","mod":"7E1","req":"2102","status":"ok","resp":"610200000000000000000020"}""",
            """{"t_ms":700,"ts":1,"kind":"dtc_decoded","mod":"7E0","mode":"03","codes":["P2426"]}""",
        )
        val acc = TripReport.fromNdjson(lines)
        val stopped = acc.bands.getValue(TripReport.Band.STOPPED)
        assertEquals(1, stopped.mafN)
        assertEquals(3.4, stopped.lambda()!!, 0.1)
        assertEquals(listOf("P2426"), acc.dtcsAtStart!!["03"])
    }
}
