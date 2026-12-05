package co.rotalabs.obd.core

/** Combustíveis que o dono escolhe na Garagem. O texto é o que fica gravado em `garagem.json`. */
object Fuels {
    const val DIESEL = "Diesel"
    const val GASOLINE = "Gasolina"
    const val ETHANOL = "Etanol"
    const val FLEX = "Flex"
    const val OTHER = "Outro"
    val all = listOf(GASOLINE, ETHANOL, FLEX, DIESEL, OTHER)

    /** O que pode estar no tanque de um carro flex. */
    val inFlexTank = listOf(GASOLINE, ETHANOL)

    fun same(a: String, b: String): Boolean = a.trim().equals(b, ignoreCase = true)

    /** Motor de ignição por centelha: queima na proporção certa de ar, então o ar admitido dá o combustível. */
    fun spark(fuel: String): Boolean = same(fuel, GASOLINE) || same(fuel, ETHANOL) || same(fuel, FLEX)
}

/**
 * Como o consumo é calculado em cada carro. O app escolhe o melhor caminho que o carro permite e, quando
 * nenhum serve, não mostra consumo: número errado é pior que número ausente.
 *
 * 1. [FuelRate]: a central informa a vazão (PID 5E). Vale para qualquer combustível.
 * 2. [DieselLoad]: diesel com o volume de referência conhecido (perfil do carro). Hoje, só a Pajero 4M41.
 * 3. [Maf]: gasolina, etanol ou flex com sensor de fluxo de ar (PID 10).
 * 4. [SpeedDensity]: gasolina, etanol ou flex sem MAF, pela pressão do coletor e pela cilindrada.
 *
 * Diesel sem o PID 5E e sem perfil fica sem consumo: ele trabalha com sobra de ar, então o ar não diz
 * quanto combustível entrou.
 *
 * Os caminhos 3 e 4 supõem mistura na proporção certa (λ = 1). Com o pé no fundo o motor enriquece e, no
 * freio motor, corta a injeção: nesses momentos a estimativa erra. Na média de uma viagem o erro costuma
 * ficar abaixo de 10% com MAF e de 15% pela pressão do coletor.
 */
sealed class FuelModel(
    /** PIDs do modo 01 que a conta usa, além da velocidade (0D). */
    val needs: List<Int>,
    /** Explicação curta que aparece embaixo do valor no Ao vivo. */
    val note: String,
) {
    /** Litros por hora com as leituras recentes; null se faltar alguma (falha de leitura nunca vira zero). */
    abstract fun litersPerHour(read: (Int) -> Double?): Double?

    /** Injeção cortada (freio motor): o carro anda sem gastar. Só nos caminhos que conseguem ver isso. */
    open fun fuelCut(read: (Int) -> Double?): Boolean = false

    object FuelRate : FuelModel(listOf(PID_FUEL_RATE), "vazão informada pela central") {
        override fun litersPerHour(read: (Int) -> Double?): Double? = read(PID_FUEL_RATE)
        override fun fuelCut(read: (Int) -> Double?): Boolean = read(PID_FUEL_RATE)?.let { it <= 0.0 } ?: false
    }

    class DieselLoad(
        val refMm3: Double = FuelEstimate.DEFAULT_REF_MM3,
        val cylinders: Int = FuelEstimate.CYLINDERS,
    ) : FuelModel(listOf(PID_LOAD, PID_RPM), "estimado pela carga e rotação") {
        override fun litersPerHour(read: (Int) -> Double?): Double? {
            val load = read(PID_LOAD) ?: return null
            val rpm = read(PID_RPM) ?: return null
            return FuelEstimate.litersPerHour(load, rpm, refMm3, cylinders)
        }

        override fun fuelCut(read: (Int) -> Double?): Boolean = read(PID_LOAD)?.let { it <= 0.0 } ?: false
    }

    class Maf(val mixture: Mixture) :
        FuelModel(listOf(PID_MAF) + mixture.needs, "estimado pelo ar admitido (MAF)" + mixture.noteSuffix) {
        override fun litersPerHour(read: (Int) -> Double?): Double? {
            val maf = read(PID_MAF) ?: return null
            val air = mixture.airGramsPerLiter(read) ?: return null
            return maf.coerceAtLeast(0.0) * 3600.0 / air
        }
    }

    class SpeedDensity(val mixture: Mixture, val displacementL: Double) :
        FuelModel(listOf(PID_MAP, PID_INTAKE_TEMP, PID_RPM) + mixture.needs, "estimado pela pressão do coletor e cilindrada" + mixture.noteSuffix) {
        override fun litersPerHour(read: (Int) -> Double?): Double? {
            val map = read(PID_MAP) ?: return null
            val intake = read(PID_INTAKE_TEMP) ?: return null
            val rpm = read(PID_RPM) ?: return null
            val air = mixture.airGramsPerLiter(read) ?: return null
            return airGramsPerSecond(map, intake, rpm, displacementL) * 3600.0 / air
        }
    }

    /** Quanto ar queima 1 litro do que está no tanque. */
    sealed class Mixture(val needs: List<Int>, val noteSuffix: String) {
        abstract fun airGramsPerLiter(read: (Int) -> Double?): Double?

        class Fixed(val airPerLiter: Double, noteSuffix: String = "") : Mixture(emptyList(), noteSuffix) {
            override fun airGramsPerLiter(read: (Int) -> Double?): Double = airPerLiter
        }

        /** Flex com sensor: a central informa o teor de etanol (PID 52). */
        object EthanolSensor : Mixture(listOf(PID_ETHANOL), " e teor de etanol") {
            override fun airGramsPerLiter(read: (Int) -> Double?): Double? = read(PID_ETHANOL)?.let(::airPerLiterForEthanol)
        }
    }

    companion object {
        const val PID_LOAD = 0x04
        const val PID_MAP = 0x0B
        const val PID_RPM = 0x0C
        const val PID_SPEED = 0x0D
        const val PID_INTAKE_TEMP = 0x0F
        const val PID_MAF = 0x10
        const val PID_ETHANOL = 0x52
        const val PID_FUEL_RATE = 0x5E

        /**
         * Gramas de ar para queimar 1 litro: proporção estequiométrica × densidade.
         * Gasolina comum brasileira (30% de etanol anidro): 12,9 × 758 g/L. Etanol hidratado: 8,4 × 809 g/L.
         */
        const val AIR_PER_LITER_GASOLINE = 12.9 * 758.0
        const val AIR_PER_LITER_ETHANOL = 8.4 * 809.0

        /** Teor de etanol da gasolina comum, em %: abaixo disso o PID 52 é tratado como gasolina. */
        const val GASOLINE_ETHANOL_PCT = 30.0

        /** Enchimento do cilindro em relação ao ideal (eficiência volumétrica) num motor aspirado comum. */
        const val VOLUMETRIC_EFFICIENCY = 0.85

        private const val AIR_MOLAR_MASS = 28.964 // g/mol
        private const val GAS_CONSTANT = 8.314 // J/(mol·K)

        /** Mistura em volume entre a gasolina comum (30% de etanol) e o etanol puro (100%). */
        fun airPerLiterForEthanol(ethanolPct: Double): Double {
            val x = ((ethanolPct - GASOLINE_ETHANOL_PCT) / (100.0 - GASOLINE_ETHANOL_PCT)).coerceIn(0.0, 1.0)
            return AIR_PER_LITER_GASOLINE + x * (AIR_PER_LITER_ETHANOL - AIR_PER_LITER_GASOLINE)
        }

        /**
         * Ar admitido sem MAF: densidade do ar no coletor (pressão e temperatura) × volume aspirado.
         * Motor de quatro tempos enche os cilindros uma vez a cada duas voltas.
         */
        fun airGramsPerSecond(mapKpa: Double, intakeC: Double, rpm: Double, displacementL: Double): Double {
            val kelvin = intakeC + 273.15
            if (kelvin <= 0.0) return 0.0
            val density = mapKpa.coerceAtLeast(0.0) * AIR_MOLAR_MASS / (GAS_CONSTANT * kelvin) // g/L
            return rpm.coerceAtLeast(0.0) / 120.0 * displacementL * VOLUMETRIC_EFFICIENCY * density
        }

        /**
         * O caminho de consumo deste carro, ou null se nenhum serve. [supported] são os PIDs que o motor informou;
         * [dieselProfile] é o volume de referência do perfil do carro (só existe com a calibração conferida).
         */
        fun choose(vehicle: Vehicle, supported: Collection<Int>, dieselProfile: DieselLoad? = null): FuelModel? {
            val model = when {
                PID_FUEL_RATE in supported -> FuelRate
                dieselProfile != null -> dieselProfile
                !Fuels.spark(vehicle.fuel) -> null
                else -> mixture(vehicle, supported)?.let { mix ->
                    val displacement = vehicle.displacementL?.takeIf { it > 0.0 }
                    when {
                        PID_MAF in supported -> Maf(mix)
                        displacement != null -> SpeedDensity(mix, displacement)
                        else -> null
                    }
                }
            } ?: return null
            return model.takeIf { (it.needs + PID_SPEED).all { pid -> pid in supported } }
        }

        /** Frase para a Garagem: como o consumo é calculado neste carro ou o que falta para calcular. */
        fun status(vehicle: Vehicle, supported: Collection<Int>, model: FuelModel?): String = when {
            model != null -> "Consumo: ${model.note}."
            vehicle.fuel.isBlank() -> "Escolha o combustível para o app saber como calcular o consumo."
            supported.isEmpty() -> "Conecte ao carro uma vez para o app descobrir como calcular o consumo."
            Fuels.same(vehicle.fuel, Fuels.DIESEL) ->
                "Sem consumo neste carro por enquanto: a central não informa a vazão de combustível e ainda não há perfil " +
                    "para este motor. Rode a Descoberta e envie os dados para montarmos."
            !Fuels.spark(vehicle.fuel) -> "Sem consumo neste carro: a central não informa a vazão de combustível."
            Fuels.same(vehicle.fuel, Fuels.FLEX) && PID_ETHANOL !in supported && vehicle.tankFuel.isBlank() ->
                "Carro flex sem sensor de etanol: escolha o que está no tanque para o app calcular o consumo."
            PID_MAF !in supported && (vehicle.displacementL ?: 0.0) <= 0.0 ->
                "Informe a cilindrada: este carro não tem sensor de fluxo de ar e o consumo sai pela pressão do coletor."
            else -> "Sem consumo neste carro: a central não informa os dados necessários."
        }

        private fun mixture(vehicle: Vehicle, supported: Collection<Int>): Mixture? = when {
            Fuels.same(vehicle.fuel, Fuels.GASOLINE) -> Mixture.Fixed(AIR_PER_LITER_GASOLINE)
            Fuels.same(vehicle.fuel, Fuels.ETHANOL) -> Mixture.Fixed(AIR_PER_LITER_ETHANOL)
            !Fuels.same(vehicle.fuel, Fuels.FLEX) -> null
            PID_ETHANOL in supported -> Mixture.EthanolSensor
            Fuels.same(vehicle.tankFuel, Fuels.ETHANOL) -> Mixture.Fixed(AIR_PER_LITER_ETHANOL, ", com etanol no tanque")
            Fuels.same(vehicle.tankFuel, Fuels.GASOLINE) -> Mixture.Fixed(AIR_PER_LITER_GASOLINE, ", com gasolina no tanque")
            // Flex sem sensor e sem o dono dizer o que abasteceu: a diferença entre os dois passa de 40%.
            else -> null
        }
    }
}
