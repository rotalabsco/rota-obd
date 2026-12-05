package co.rotalabs.obd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelModelTest {
    private fun readings(vararg v: Pair<Int, Double>): (Int) -> Double? = mapOf(*v)::get

    private val pajeroPids = listOf(0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x23, 0x2C, 0x33, 0x49)

    @Test
    fun vazaoDaCentralValeParaQualquerCombustivel() {
        val m = FuelModel.choose(Vehicle(fuel = Fuels.DIESEL), listOf(0x0C, 0x0D, 0x5E))
        assertTrue(m is FuelModel.FuelRate)
        assertEquals(6.4, m!!.litersPerHour(readings(0x5E to 6.4))!!, 1e-9)
        assertTrue(m.fuelCut(readings(0x5E to 0.0)))
        assertNull("falha de leitura não vira zero", m.litersPerHour(readings()))
        // Combustível ainda não informado: a vazão da central não depende dele.
        assertTrue(FuelModel.choose(Vehicle(), listOf(0x0C, 0x0D, 0x5E)) is FuelModel.FuelRate)
    }

    @Test
    fun dieselSoComPerfil() {
        val diesel = Vehicle(fuel = Fuels.DIESEL, displacementL = 2.8)
        assertNull("diesel sem perfil e sem PID 5E fica sem consumo", FuelModel.choose(diesel, pajeroPids))
        val m = FuelModel.choose(diesel, pajeroPids, FuelModel.DieselLoad())
        assertTrue(m is FuelModel.DieselLoad)
        // Mesma conta de sempre da Pajero.
        assertEquals(FuelEstimate.litersPerHour(30.0, 1980.0), m!!.litersPerHour(readings(0x04 to 30.0, 0x0C to 1980.0))!!, 1e-9)
        assertTrue(m.fuelCut(readings(0x04 to 0.0)))
        assertNull(m.litersPerHour(readings(0x04 to 30.0)))
    }

    @Test
    fun gasolinaComMaf() {
        val m = FuelModel.choose(Vehicle(fuel = Fuels.GASOLINE), listOf(0x0C, 0x0D, 0x10))
        assertTrue(m is FuelModel.Maf)
        // 10 g/s de ar ÷ 12,9 = 0,775 g/s de gasolina = 2.791 g/h ÷ 758 g/L ≈ 3,68 L/h.
        assertEquals(3.68, m!!.litersPerHour(readings(0x10 to 10.0))!!, 0.01)
        // A 80 km/h: ≈ 21,7 km/L.
        assertEquals(21.7, FuelEstimate.kmPerLiter(80.0, m.litersPerHour(readings(0x10 to 10.0))!!)!!, 0.1)
    }

    @Test
    fun etanolGastaMaisQueGasolinaComOMesmoAr() {
        val g = FuelModel.choose(Vehicle(fuel = Fuels.GASOLINE), listOf(0x0C, 0x0D, 0x10))!!.litersPerHour(readings(0x10 to 10.0))!!
        val e = FuelModel.choose(Vehicle(fuel = Fuels.ETHANOL), listOf(0x0C, 0x0D, 0x10))!!.litersPerHour(readings(0x10 to 10.0))!!
        // Etanol rende perto de 70% da gasolina.
        assertEquals(0.70, g / e, 0.02)
    }

    @Test
    fun flexPrecisaSaberOQueEstaNoTanque() {
        val pids = listOf(0x0C, 0x0D, 0x10)
        assertNull("flex sem sensor e sem escolha: sem consumo", FuelModel.choose(Vehicle(fuel = Fuels.FLEX), pids))
        val etanol = FuelModel.choose(Vehicle(fuel = Fuels.FLEX, tankFuel = Fuels.ETHANOL), pids)!!
        val gasolina = FuelModel.choose(Vehicle(fuel = Fuels.FLEX, tankFuel = Fuels.GASOLINE), pids)!!
        assertTrue(etanol.litersPerHour(readings(0x10 to 10.0))!! > gasolina.litersPerHour(readings(0x10 to 10.0))!!)
        assertTrue(etanol.note.contains("etanol no tanque"))
        // Com o PID 52 a central diz o teor: 30% é gasolina comum, 100% é etanol.
        val sensor = FuelModel.choose(Vehicle(fuel = Fuels.FLEX), pids + 0x52)!!
        assertTrue(0x52 in sensor.needs)
        assertEquals(gasolina.litersPerHour(readings(0x10 to 10.0))!!, sensor.litersPerHour(readings(0x10 to 10.0, 0x52 to 30.0))!!, 1e-9)
        assertEquals(etanol.litersPerHour(readings(0x10 to 10.0))!!, sensor.litersPerHour(readings(0x10 to 10.0, 0x52 to 100.0))!!, 1e-9)
        assertNull(sensor.litersPerHour(readings(0x10 to 10.0)))
    }

    @Test
    fun semMafUsaPressaoDoColetorECilindrada() {
        val pids = listOf(0x0B, 0x0C, 0x0D, 0x0F)
        assertNull("sem MAF e sem cilindrada não há como estimar", FuelModel.choose(Vehicle(fuel = Fuels.GASOLINE), pids))
        val m = FuelModel.choose(Vehicle(fuel = Fuels.GASOLINE, displacementL = 2.0), pids)
        assertTrue(m is FuelModel.SpeedDensity)
        // 2.0 a 3.000 rpm, coletor a 100 kPa e 27 °C: 25 enchimentos/s × 2 L × 0,85 × 1,161 g/L ≈ 49,3 g/s de ar.
        assertEquals(49.3, FuelModel.airGramsPerSecond(100.0, 26.85, 3000.0, 2.0), 0.1)
        val lph = m!!.litersPerHour(readings(0x0B to 100.0, 0x0F to 26.85, 0x0C to 3000.0))!!
        assertEquals(49.3 * 3600 / FuelModel.AIR_PER_LITER_GASOLINE, lph, 0.05)
        assertNull("sem o PID do coletor no carro, sem consumo", FuelModel.choose(Vehicle(fuel = Fuels.GASOLINE, displacementL = 2.0), listOf(0x0C, 0x0D, 0x0F)))
    }

    @Test
    fun fraseDaGaragem() {
        assertTrue(FuelModel.status(Vehicle(), emptyList(), null).startsWith("Escolha o combustível"))
        assertTrue(FuelModel.status(Vehicle(fuel = Fuels.GASOLINE), emptyList(), null).startsWith("Conecte"))
        assertTrue(FuelModel.status(Vehicle(fuel = Fuels.DIESEL), pajeroPids, null).contains("ainda não há perfil"))
        assertTrue(FuelModel.status(Vehicle(fuel = Fuels.FLEX), listOf(0x0C, 0x0D, 0x10), null).contains("o que está no tanque"))
        assertTrue(FuelModel.status(Vehicle(fuel = Fuels.GASOLINE), listOf(0x0B, 0x0C, 0x0D, 0x0F), null).startsWith("Informe a cilindrada"))
        assertEquals("Consumo: vazão informada pela central.", FuelModel.status(Vehicle(), listOf(0x5E), FuelModel.FuelRate))
    }

    @Test
    fun perfilPreencheOCarroEACalibracaoErradaNao() {
        val pajero = PerfilMitsubishi.describe(Vehicle(calibration = "1860C02202"))
        assertEquals("Mitsubishi Pajero Full · 3.2 DI-D 4M41 · Diesel · Automático", pajero.description)
        assertTrue(pajero.identified)
        // O que o dono já informou não é trocado.
        assertEquals("Pajero Dakar", PerfilMitsubishi.describe(Vehicle(calibration = "1860C02202", model = "Pajero Dakar")).model)
        val outro = Vehicle(calibration = "ABC")
        assertEquals(outro, PerfilMitsubishi.describe(outro))
        assertTrue(!outro.identified)
    }

    @Test
    fun carroNovoGravaELeDeVolta() {
        val v = Vehicle(make = "Volkswagen", model = "Polo", year = 2022, engine = "1.0 TSI", fuel = Fuels.FLEX, tankFuel = Fuels.ETHANOL, displacementL = 1.0, transmission = "Automático")
        val back = Garage.fromJson(Garage.toJson(GarageData(vehicle = v))).vehicle
        assertEquals(v, back)
        assertEquals("Volkswagen Polo 2022 · 1.0 TSI · Flex · Automático", back.description)
    }

    @Test
    fun relatorioIdentificaOCarroSemONumeroDeSerie() {
        assertEquals("JMYLYV98WEJ******", Discovery.maskVin("JMYLYV98WEJ123456"))
        assertEquals("CURTO", Discovery.maskVin("CURTO"))
        val text = Discovery.textReport(null, emptyList(), "versão 1.0.0 (build 31)", "Mitsubishi Pajero Full 2014 · Diesel")
        assertTrue(text.contains("Carro: Mitsubishi Pajero Full 2014 · Diesel"))
        assertTrue(Discovery.newCarIssueUrl("VW Polo 2022").endsWith("template=novo-carro.yml&title=Novo+carro%3A+VW+Polo+2022"))
        assertTrue(ExportLayout.readme(emptyList(), null, "VW Polo 2022").contains("Carro: VW Polo 2022"))
    }
}
