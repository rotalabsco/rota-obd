package co.rotalabs.obd.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Linha de base de eficiência de uma gravação de viagem: consumo, lambda estimado, EGR e sensores por faixa
 * de velocidade.
 *
 * Lambda (λ) é o ar que entrou dividido pelo ar que o diesel queimaria por completo (14,5 g de ar por grama de
 * diesel). Diesel trabalha sempre com sobra de ar: 3 a 8 na marcha lenta, 2 a 3 em cruzeiro leve, 1,2 a 1,4 com
 * o pé no fundo (abaixo disso, fumaça preta). O carro não tem sonda lambda; aqui o ar vem do MAF (PID 10) e o
 * diesel do mesmo modelo do consumo ([FuelEstimate]: carga × 122 mm³).
 *
 * Limites, que vão escritos no relatório:
 * - em carga baixa o modelo superestima o diesel (lenta: ~17 mm³ pela carga contra 8–10 mm³ no 21 4A), então o
 *   λ ali é um piso;
 * - depois de uma reprogramação, a carga que a central informa pode não corresponder mais ao diesel injetado, e
 *   sem a EGR o MAF sobe em carga parcial: o consumo e o λ estimados deixam de valer para comparar antes e
 *   depois. Para isso servem os abastecimentos de tanque cheio e os sensores (MAF, turbo, rail).
 */
object TripReport {
    /** Densidade do diesel, g/cm³ (= mg/mm³). */
    const val DIESEL_DENSITY = 0.835

    /** Gramas de ar para queimar 1 g de diesel por completo. */
    const val STOICH_DIESEL = 14.5

    /** Carga abaixo disso é corte de injeção ou quase: não existe λ. */
    const val MIN_LOAD_FOR_LAMBDA = 2.0

    /** Uma leitura de MAF ou EGR só é cruzada com carga, rotação e velocidade lidas até esse tempo antes. */
    const val PAIR_MS = 1_500L

    /** O erro da EGR (2D) é cruzado com a abertura comandada (2C) lida até esse tempo antes (vêm em sequência). */
    const val EGR_PAIR_MS = 5_000L

    /** EGR comandada a partir disso conta como aberta; abaixo, o PID 2D não quer dizer nada. */
    const val EGR_OPEN_PCT = 5.0

    /** Pé no fundo. */
    const val FULL_LOAD_PCT = 90.0

    /** Leituras de pé no fundo necessárias para dar um número. */
    const val MIN_FULL_LOAD_SAMPLES = 5

    /** Barométrica mais velha que isso não serve para o turbo. */
    private const val BARO_FRESH_MS = 60_000L

    /** Carga e velocidade para somar o consumo: as mesmas regras do consumo do Ao vivo. */
    private const val FUEL_FRESH_MS = 10_000L

    /** Diesel em g/s pelo modelo de consumo. */
    fun fuelGramsPerSecond(loadPct: Double, rpm: Double, refMm3: Double = FuelEstimate.DEFAULT_REF_MM3): Double =
        FuelEstimate.litersPerHour(loadPct, rpm, refMm3) * DIESEL_DENSITY * 1000.0 / 3600.0

    /** λ estimado; null sem leitura, no corte de injeção ou com o motor parado. */
    fun lambda(mafGs: Double?, loadPct: Double?, rpm: Double?, refMm3: Double = FuelEstimate.DEFAULT_REF_MM3): Double? {
        if (mafGs == null || loadPct == null || rpm == null) return null
        if (mafGs <= 0.0 || loadPct < MIN_LOAD_FOR_LAMBDA || rpm < 300.0) return null
        val fuel = fuelGramsPerSecond(loadPct, rpm, refMm3)
        if (fuel <= 0.0) return null
        return mafGs / fuel / STOICH_DIESEL
    }

    /** Faixas de velocidade, cobrindo tudo: cidade a 40–60 e estrada a 95–120 ficam separadas. */
    enum class Band(val label: String, val upTo: Double) {
        STOPPED("Parado", FuelEstimate.MOVING_KMH),
        CITY_SLOW("5–40 km/h", 40.0),
        CITY("40–60 km/h", 60.0),
        ROAD("60–95 km/h", 95.0),
        CRUISE("95–120 km/h", 120.0),
        FAST("Acima de 120 km/h", Double.MAX_VALUE),
        ;

        companion object {
            fun of(speedKmh: Double): Band = entries.first { speedKmh < it.upTo }
        }
    }

    /**
     * Fase da condução em cada momento, pelo pedal, pela carga e pela variação da velocidade nos últimos segundos.
     *
     * Na Pajero em D, com o pé solto, o conversor desacopla e o motor volta à lenta (~700 rpm a 70 km/h) com a
     * carga em ~13%, não em 0: isso é [COAST], separado do cruzeiro pelo pedal (PID 49, 0 com o pé solto). Carga 0
     * andando ([FUEL_CUT]) só acontece no freio motor, no manual.
     */
    enum class Phase(val label: String, val id: String) {
        IDLE("Parado (lenta)", "parado"),
        ACCEL("Acelerando (arrancada, retomada)", "acelerando"),
        CRUISE("Cruzeiro (velocidade estável)", "cruzeiro"),
        DECEL("Desacelerando com o pé no acelerador", "desacelerando"),
        COAST("Pé solto, embalado (motor em lenta)", "embalado"),
        FUEL_CUT("Pé solto, freio motor (sem injeção)", "freio_motor"),
    }

    /** Pedal abaixo disso é pé solto (o PID 49 fica em 0 com o pé solto na Pajero). */
    const val PEDAL_OFF_PCT = 3.0

    /** Sem leitura do pedal: andando com a rotação abaixo disso, o carro está embalado em D. */
    const val COAST_RPM = 900.0

    /** Motor abaixo disso está frio: consome mais e a EGR costuma ficar fechada. */
    const val COLD_ENGINE_C = 70.0

    /** Patinação do conversor: só com o pé no acelerador e a partir dessa velocidade. */
    const val SLIP_MIN_KMH = 20.0

    /** Rotação/velocidade acima do valor baixo da marcha por mais que isso conta como patinando. */
    const val SLIP_MARGIN = 0.05

    private const val COOLANT_FRESH_MS = 15_000L

    /** A partir dessa variação (km/h por segundo) o carro está acelerando ou desacelerando. */
    const val ACCEL_KMH_PER_S = 1.0

    /** Janela para medir a variação da velocidade (o PID 0D vem em km/h inteiros, ~1 vez por segundo). */
    const val SLOPE_WINDOW_MS = 4_000L
    private const val SLOPE_MIN_MS = 1_500L

    /** A marcha (21 02 do câmbio, 1 vez por volta da gravação, ~3–4 s) vale até esse tempo depois de lida. */
    const val GEAR_FRESH_MS = 8_000L

    fun phase(speedKmh: Double, loadPct: Double, slopeKmhPerS: Double?, pedalPct: Double? = null, rpm: Double? = null): Phase = when {
        speedKmh < FuelEstimate.MOVING_KMH -> Phase.IDLE
        loadPct <= 0.0 -> Phase.FUEL_CUT
        pedalPct != null && pedalPct < PEDAL_OFF_PCT -> Phase.COAST
        pedalPct == null && rpm != null && rpm < COAST_RPM -> Phase.COAST
        slopeKmhPerS != null && slopeKmhPerS >= ACCEL_KMH_PER_S -> Phase.ACCEL
        slopeKmhPerS != null && slopeKmhPerS <= -ACCEL_KMH_PER_S -> Phase.DECEL
        else -> Phase.CRUISE
    }

    /** Tempo, distância, diesel e rotação somados (por fase, por marcha, por faixa em cruzeiro). */
    class Agg {
        var ms = 0L
        var km = 0.0
        var liters = 0.0
        var rpmMs = 0.0
        val gearMs = HashMap<Int, Long>()

        fun add(dt: Long, km: Double, liters: Double, rpm: Double, gear: Int?) {
            ms += dt
            this.km += km
            this.liters += liters
            rpmMs += rpm * dt
            gear?.let { gearMs[it] = (gearMs[it] ?: 0L) + dt }
        }

        fun kmPerLiter(): Double? = if (km < 0.1 || liters <= 0.0) null else km / liters
        fun litersPerHour(): Double? = if (ms < 5_000L) null else liters / (ms / 3_600_000.0)
        fun rpm(): Double? = if (ms == 0L) null else rpmMs / ms
        fun mainGear(): Int? = gearMs.maxByOrNull { it.value }?.key
    }

    /** Um momento da viagem, a cada rotação lida: o que vai para a linha `consumo` da sessão. */
    data class Sample(
        val band: Band,
        val phase: Phase,
        val speedKmh: Double,
        val rpm: Double,
        val loadPct: Double,
        val litersPerHour: Double,
        /** Instantâneo, sem suavizar; null parado. */
        val kmPerLiter: Double?,
        val slopeKmhPerS: Double?,
        val gear: Int?,
        val pedalPct: Double?,
        val coolantC: Double?,
        /** Rotação ÷ velocidade, para a patinação do conversor; null abaixo de 5 km/h. */
        val rpmPerKmh: Double?,
    )

    /** Primeira vez que um código apareceu na gravação, com o que o carro fazia na hora. */
    data class DtcSeen(
        val code: String,
        val mode: String,
        val tMs: Long,
        val speedKmh: Double?,
        val loadPct: Double?,
        val egrPct: Double?,
        val coolantC: Double?,
    )

    class BandStats {
        var ms = 0L
        var km = 0.0
        var liters = 0.0
        var fuelCutMs = 0L

        // λ: soma das vazões nas leituras do MAF com carga; λ da faixa = Σar / (Σdiesel × 14,5).
        var airGs = 0.0
        var fuelGs = 0.0
        var lambdaSamples = 0

        var mafSum = 0.0
        var mafN = 0
        var mapSum = 0.0
        var mapN = 0
        var boostSum = 0.0
        var boostN = 0
        var railSum = 0.0
        var railN = 0

        var egrN = 0
        var egrSum = 0.0
        var egrOpenN = 0
        var egrErrN = 0
        var egrErrAbsSum = 0.0

        fun kmPerLiter(): Double? = if (km < 0.1 || liters <= 0.0) null else km / liters
        fun litersPerHour(): Double? = if (ms < 10_000L) null else liters / (ms / 3_600_000.0)
        fun lambda(): Double? = if (lambdaSamples == 0 || fuelGs <= 0.0) null else airGs / fuelGs / STOICH_DIESEL
    }

    /**
     * Recebe as leituras de PID do motor na ordem em que chegam ([add]) e acumula por faixa. Uma instância por
     * gravação: não é o mesmo acumulador do consumo do Ao vivo, que atravessa paradas curtas.
     */
    class Accumulator(private val refMm3: Double = FuelEstimate.DEFAULT_REF_MM3) {
        private val last = HashMap<Int, Pair<Long, Double>>()
        private var lastRpmMs: Long? = null
        val bands: Map<Band, BandStats> = Band.entries.associateWith { BandStats() }
        val fullLoadLambdas = mutableListOf<Double>()
        val phases: Map<Phase, Agg> = Phase.entries.associateWith { Agg() }
        val cruiseByBand: Map<Band, Agg> = Band.entries.associateWith { Agg() }
        val gears = java.util.TreeMap<Int, Agg>()
        /** Rotação ÷ velocidade por marcha, com o pé no acelerador a partir de [SLIP_MIN_KMH]. */
        val gearRatios = java.util.TreeMap<Int, MutableList<Double>>()
        val cold = Agg()
        var firstBaro: Double? = null
            private set
        var lastBaro: Double? = null
            private set
        /** Códigos na primeira leitura da gravação (modo → códigos) e os que apareceram depois. */
        var dtcsAtStart: Map<String, List<String>>? = null
            private set
        val dtcsAppeared = mutableListOf<DtcSeen>()
        private val dtcKnown = HashSet<String>()
        var dtcReads = 0
            private set
        private val speeds = ArrayDeque<Pair<Long, Double>>()
        private var gear: Pair<Long, Int>? = null
        var firstMs: Long? = null
            private set
        var lastMs: Long? = null
            private set

        private fun fresh(pid: Int, now: Long, maxAge: Long): Double? =
            last[pid]?.takeIf { now - it.first in 0..maxAge }?.second

        /**
         * Resultado de uma leitura de códigos do motor ([mode] 03 armazenados, 07 pendentes). [codes] null é
         * leitura que falhou: não conta como "sem códigos".
         */
        fun dtcs(tMs: Long, mode: String, codes: List<String>?) {
            if (codes == null) return
            if (firstMs == null) firstMs = tMs
            dtcReads++
            val start = dtcsAtStart
            if (start == null || (mode !in start && dtcsAppeared.isEmpty() && tMs - (firstMs ?: tMs) < 60_000L)) {
                dtcsAtStart = (start ?: emptyMap()) + (mode to codes)
                codes.forEach { dtcKnown += "$mode:$it" }
                return
            }
            for (c in codes) {
                if (!dtcKnown.add("$mode:$c")) continue
                dtcsAppeared += DtcSeen(
                    c, mode, tMs, fresh(0x0D, tMs, FUEL_FRESH_MS), fresh(0x04, tMs, FUEL_FRESH_MS),
                    fresh(0x2C, tMs, FUEL_FRESH_MS), fresh(0x05, tMs, COOLANT_FRESH_MS),
                )
            }
        }

        /** Marcha engatada lida do câmbio (perfil da Pajero); null em P, R, N ou sem leitura. */
        fun gear(tMs: Long, g: Int?) {
            gear = g?.let { tMs to it }
        }

        /** Variação da velocidade em km/h por segundo na janela recente; null sem leituras suficientes. */
        private fun slope(now: Long): Double? {
            val first = speeds.firstOrNull() ?: return null
            val lastS = speeds.last()
            val dt = lastS.first - first.first
            if (dt < SLOPE_MIN_MS || now - lastS.first > PAIR_MS) return null
            return (lastS.second - first.second) / (dt / 1000.0)
        }

        /** Acumula a leitura; devolve o momento da viagem quando é uma rotação que entrou na conta do consumo. */
        fun add(tMs: Long, pid: Int, value: Double): Sample? {
            if (value.isNaN() || value.isInfinite()) return null
            if (firstMs == null) firstMs = tMs
            lastMs = tMs
            var sample: Sample? = null
            when (pid) {
                0x0C -> sample = addRpm(tMs, value)
                0x0D -> {
                    speeds.addLast(tMs to value)
                    while (speeds.size > 1 && tMs - speeds.first().first > SLOPE_WINDOW_MS) speeds.removeFirst()
                }
                0x10 -> addMaf(tMs, value)
                0x2C -> fresh(0x0D, tMs, PAIR_MS)?.let { speed ->
                    val b = bands.getValue(Band.of(speed))
                    b.egrN++
                    b.egrSum += value
                    if (value >= EGR_OPEN_PCT) b.egrOpenN++
                }
                0x2D -> {
                    val cmd = fresh(0x2C, tMs, EGR_PAIR_MS)
                    val speed = fresh(0x0D, tMs, EGR_PAIR_MS)
                    if (cmd != null && speed != null && cmd >= EGR_OPEN_PCT) {
                        val b = bands.getValue(Band.of(speed))
                        b.egrErrN++
                        b.egrErrAbsSum += kotlin.math.abs(value)
                    }
                }
                0x0B -> fresh(0x0D, tMs, PAIR_MS)?.let { speed ->
                    val b = bands.getValue(Band.of(speed))
                    b.mapSum += value
                    b.mapN++
                    // Turbo com a barométrica do momento (numa serra ela muda ~0,1 bar), não com a média da viagem.
                    fresh(0x33, tMs, BARO_FRESH_MS)?.let { baro -> b.boostSum += value - baro; b.boostN++ }
                }
                0x23 -> fresh(0x0D, tMs, PAIR_MS)?.let { bands.getValue(Band.of(it)).apply { railSum += value; railN++ } }
                0x33 -> { if (firstBaro == null) firstBaro = value; lastBaro = value }
            }
            last[pid] = tMs to value
            return sample
        }

        /** Consumo e tempo: a cada rotação, com a mesma conta e os mesmos cortes do [FuelEstimate.Trip]. */
        private fun addRpm(tMs: Long, rpm: Double): Sample? {
            val prev = lastRpmMs
            lastRpmMs = tMs
            val load = fresh(0x04, tMs, FUEL_FRESH_MS) ?: return null
            val speed = fresh(0x0D, tMs, FUEL_FRESH_MS) ?: return null
            if (prev == null) return null
            val dt = tMs - prev
            if (dt <= 0 || dt > FuelEstimate.MAX_GAP_MS) return null
            val h = dt / 3_600_000.0
            val band = Band.of(speed)
            val b = bands.getValue(band)
            val lph = FuelEstimate.litersPerHour(load, rpm, refMm3)
            val km = speed.coerceAtLeast(0.0) * h
            b.ms += dt
            b.km += km
            b.liters += lph * h
            if (load <= 0.0 && speed >= FuelEstimate.MOVING_KMH) b.fuelCutMs += dt
            val sl = slope(tMs)
            val pedal = fresh(0x49, tMs, PAIR_MS)
            val ph = phase(speed, load, sl, pedal, rpm)
            val g = gear?.takeIf { tMs - it.first in 0..GEAR_FRESH_MS }?.second?.takeIf { speed >= FuelEstimate.MOVING_KMH }
            val coolant = fresh(0x05, tMs, COOLANT_FRESH_MS)
            val ratio = if (speed >= FuelEstimate.MOVING_KMH) rpm / speed else null
            phases.getValue(ph).add(dt, km, lph * h, rpm, g)
            if (ph == Phase.CRUISE) cruiseByBand.getValue(band).add(dt, km, lph * h, rpm, g)
            if (g != null) gears.getOrPut(g) { Agg() }.add(dt, km, lph * h, rpm, g)
            if (coolant != null && coolant < COLD_ENGINE_C) cold.add(dt, km, lph * h, rpm, g)
            // Embalado (pé solto) a rotação cai abaixo da do conversor travado: só entra com o pé no acelerador.
            val footOn = if (pedal != null) pedal >= PEDAL_OFF_PCT else load > 0.0 && ph != Phase.COAST
            if (g != null && ratio != null && speed >= SLIP_MIN_KMH && footOn && ph != Phase.FUEL_CUT) {
                gearRatios.getOrPut(g) { mutableListOf() } += ratio
            }
            return Sample(band, ph, speed, rpm, load, lph, FuelEstimate.kmPerLiter(speed, lph), sl, g, pedal, coolant, ratio)
        }

        private fun addMaf(tMs: Long, maf: Double) {
            val speed = fresh(0x0D, tMs, PAIR_MS) ?: return
            val b = bands.getValue(Band.of(speed))
            b.mafSum += maf
            b.mafN++
            val load = fresh(0x04, tMs, PAIR_MS) ?: return
            val rpm = fresh(0x0C, tMs, PAIR_MS) ?: return
            val l = lambda(maf, load, rpm, refMm3) ?: return
            b.airGs += maf
            b.fuelGs += fuelGramsPerSecond(load, rpm, refMm3)
            b.lambdaSamples++
            if (load >= FULL_LOAD_PCT) fullLoadLambdas += l
        }

        val totalMs: Long get() = bands.values.sumOf { it.ms }
        val totalKm: Double get() = bands.values.sumOf { it.km }
        val totalLiters: Double get() = bands.values.sumOf { it.liters }

        /**
         * Patinação do conversor numa marcha: valor baixo de rotação ÷ velocidade (10% mais baixos), mediana e a
         * fração das leituras mais de [SLIP_MARGIN] acima do valor baixo. Null com menos de 20 leituras.
         */
        fun slip(gear: Int): Triple<Double, Double, Double>? {
            val r = gearRatios[gear]?.takeIf { it.size >= 20 }?.sorted() ?: return null
            val low = r[(r.size - 1) / 10]
            val above = r.count { it > low * (1 + SLIP_MARGIN) }.toDouble() / r.size
            return Triple(low, r[r.size / 2], above)
        }

        /** λ com o pé no fundo: os 10% mais baixos e a mediana. Null com poucas leituras. */
        fun fullLoad(): Pair<Double, Double>? {
            if (fullLoadLambdas.size < MIN_FULL_LOAD_SAMPLES) return null
            val s = fullLoadLambdas.sorted()
            return s[(s.size - 1) / 10] to s[s.size / 2]
        }
    }

    /** Lê uma sessão gravada (NDJSON) e acumula as leituras de PID do motor. */
    fun fromNdjson(lines: Sequence<String>, refMm3: Double = FuelEstimate.DEFAULT_REF_MM3): Accumulator {
        val acc = Accumulator(refMm3)
        for (line in lines) {
            if (line.contains("\"kind\":\"dtc_decoded\"")) {
                val m = runCatching { MiniJson.parse(line) as? Map<*, *> }.getOrNull() ?: continue
                if (m["mod"] != Modules.ENGINE.id) continue
                val mode = m["mode"] as? String ?: continue
                if (mode != "03" && mode != "07") continue
                val t = (m["t_ms"] as? Double)?.toLong() ?: continue
                acc.dtcs(t, mode, (m["codes"] as? List<*>)?.map { it.toString() })
                continue
            }
            if (!line.contains("\"status\":\"ok\"")) continue
            val isGear = line.contains("\"kind\":\"lid_watch\"") && line.contains("\"req\":\"${PerfilMitsubishi.REQ_2102}\"")
            if (!line.contains("\"kind\":\"pid\"") && !isGear) continue
            val m = runCatching { MiniJson.parse(line) as? Map<*, *> }.getOrNull() ?: continue
            if (isGear) {
                if (m["mod"] == Modules.TRANSMISSION.id) {
                    val t = (m["t_ms"] as? Double)?.toLong() ?: continue
                    acc.gear(t, PerfilMitsubishi.gear(PerfilMitsubishi.hex(m["resp"] as? String)))
                }
                continue
            }
            if (m["mod"] != Modules.ENGINE.id) continue
            val pid = (m["req"] as? String)?.takeIf { it.length == 4 && it.startsWith("01") }?.substring(2)?.toIntOrNull(16) ?: continue
            val t = (m["t_ms"] as? Double)?.toLong() ?: continue
            val v = m["value"] as? Double ?: continue
            acc.add(t, pid, v)
        }
        return acc
    }

    private fun duration(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> "%d h %02d min".format(s / 3600, (s % 3600) / 60)
        }
    }

    private fun n(v: Double?, unit: String, casas: Int? = null): String =
        v?.let { (if (casas != null) Formato.numero(it, casas) else Formato.leitura(it, unit)) + when (unit) { "" -> ""; "%" -> "%"; else -> " $unit" } } ?: "—"

    private fun pct(part: Int, total: Int): String = if (total == 0) "—" else Formato.numero(100.0 * part / total, 0) + "%"

    /** Relatório em markdown, o mesmo que vai para o arquivo e para "Compartilhar". */
    fun text(acc: Accumulator, startedAtMillis: Long? = null, appVersion: String? = null): String = buildString {
        val used = Band.entries.filter { b -> acc.bands.getValue(b).let { it.ms > 0 || it.mafN > 0 || it.egrN > 0 || it.mapN > 0 || it.railN > 0 } }
        appendLine("# Eficiência da viagem")
        appendLine()
        val whenText = startedAtMillis?.let { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR")).format(Date(it)) + " · " } ?: ""
        val avg = if (acc.totalKm >= 1.0 && acc.totalLiters > 0) " · média ${n(acc.totalKm / acc.totalLiters, "km/L")}" else ""
        appendLine(
            "$whenText${duration(acc.totalMs)} com leitura · ${n(acc.totalKm, "km", 1)} · " +
                "${n(acc.totalLiters, "L", 2)} estimados$avg",
        )
        appVersion?.let { appendLine(); appendLine("Gravado pelo app $it.") }
        appendLine()
        appendLine("**Como ler.** O carro não tem sonda lambda. O diesel é estimado pela carga (PID 04) × 122 mm³ e o ar vem do MAF")
        appendLine("(PID 10): tudo aqui é estimativa, com erro de 10 a 15%. Em carga baixa (lenta, cruzeiro leve) o modelo")
        appendLine("superestima o diesel, então o λ ali é um piso: o real é mais alto. Em diesel, λ alto é normal; com o pé no fundo")
        appendLine("fica entre 1,2 e 1,4, e abaixo disso sai fumaça preta.")
        appendLine()
        appendLine("**Antes e depois de uma reprogramação.** Depois de mexer na central, a carga que ela informa pode não")
        appendLine("corresponder mais ao diesel injetado, e sem a EGR o MAF sobe em carga parcial: o consumo e o λ estimados")
        appendLine("deixam de valer para comparar. Para comparar, use os abastecimentos de tanque cheio da Garagem e a tabela de")
        appendLine("sensores no fim (MAF, turbo, rail).")
        appendLine()
        if (used.isEmpty()) {
            appendLine("Sem leituras de rotação, carga e velocidade suficientes para montar o relatório.")
            return@buildString
        }

        appendLine("## Consumo e λ por faixa")
        appendLine()
        appendLine("| Faixa | Tempo | km | Consumo | λ estimado | Pé solto (sem injeção) |")
        appendLine("|---|---|---|---|---|---|")
        for (band in used) {
            val b = acc.bands.getValue(band)
            val consumo = if (band == Band.STOPPED) n(b.litersPerHour(), "L/h") else n(b.kmPerLiter(), "km/L")
            val cut = if (band == Band.STOPPED || b.ms == 0L) "—" else Formato.numero(100.0 * b.fuelCutMs / b.ms, 0) + "%"
            appendLine("| ${band.label} | ${duration(b.ms)} | ${if (band == Band.STOPPED) "—" else n(b.km, "", 1)} | $consumo | ${n(b.lambda(), "", 1)} | $cut |")
        }
        appendLine()
        appendLine("Consumo de cada faixa = km da faixa ÷ litros da faixa (não é média do instantâneo).")
        appendLine()

        appendLine("## Para onde foi o diesel (por fase)")
        appendLine()
        val totalL = acc.totalLiters
        appendLine("| Fase | Tempo | % do tempo | Diesel | % do diesel | Consumo | Rotação média |")
        appendLine("|---|---|---|---|---|---|---|")
        for (ph in Phase.entries) {
            val a = acc.phases.getValue(ph)
            if (a.ms == 0L) continue
            val consumo = when (ph) {
                Phase.IDLE -> n(a.litersPerHour(), "L/h")
                Phase.FUEL_CUT -> "zero"
                else -> n(a.kmPerLiter(), "km/L")
            }
            val shareL = if (totalL <= 0.0) "—" else Formato.numero(100.0 * a.liters / totalL, 0) + "%"
            appendLine(
                "| ${ph.label} | ${duration(a.ms)} | ${Formato.numero(100.0 * a.ms / acc.totalMs.coerceAtLeast(1), 0)}% | " +
                    "${n(a.liters, "L", 2)} | $shareL | $consumo | ${n(a.rpm(), "rpm")} |",
            )
        }
        appendLine()
        appendLine(
            "Acelerando/desacelerando: velocidade variando ${Formato.numero(ACCEL_KMH_PER_S, 0)} km/h ou mais por segundo " +
                "(média de ~${SLOPE_WINDOW_MS / 1000} s), com o pé no acelerador. Embalado: pé solto em D, o conversor " +
                "desacopla e o motor fica em lenta (gasta pouco, mas gasta). Freio motor: carga 0, injeção cortada.",
        )
        appendLine()
        val c = acc.cold
        if (c.ms > 0) {
            val share = if (totalL <= 0.0) "—" else Formato.numero(100.0 * c.liters / totalL, 0) + "%"
            appendLine(
                "**Motor frio** (abaixo de ${Formato.numero(COLD_ENGINE_C, 0)} °C): ${duration(c.ms)} " +
                    "(${Formato.numero(100.0 * c.ms / acc.totalMs.coerceAtLeast(1), 0)}% do tempo), $share do diesel" +
                    (c.kmPerLiter()?.let { ", ${n(it, "km/L")} andando" } ?: "") +
                    ". Frio o motor gasta mais e a EGR costuma ficar fechada: compare viagens com o motor quente.",
            )
            appendLine()
        }
        val b0 = acc.firstBaro
        val b1 = acc.lastBaro
        if (b0 != null && b1 != null) {
            // ~8,3 m por kPa perto do nível do mar.
            val climb = (b0 - b1) * 8.3
            val what = when {
                kotlin.math.abs(climb) < 30 -> "praticamente no mesmo nível"
                climb > 0 -> "terminou ~${Formato.numero(climb, 0)} m mais alto (subida pesa no consumo)"
                else -> "terminou ~${Formato.numero(-climb, 0)} m mais baixo (descida ajuda o consumo)"
            }
            appendLine("**Altitude:** barométrica de ${n(b0, "kPa")} no início e ${n(b1, "kPa")} no fim: $what.")
            appendLine()
        }

        val cruise = Band.entries.filter { it != Band.STOPPED && acc.cruiseByBand.getValue(it).ms > 0 }
        if (cruise.isNotEmpty()) {
            appendLine("## Cruzeiro por faixa (velocidade estável)")
            appendLine()
            appendLine("| Faixa | Tempo | Consumo | Rotação média | Marcha mais usada |")
            appendLine("|---|---|---|---|---|")
            for (band in cruise) {
                val a = acc.cruiseByBand.getValue(band)
                appendLine("| ${band.label} | ${duration(a.ms)} | ${n(a.kmPerLiter(), "km/L")} | ${n(a.rpm(), "rpm")} | ${a.mainGear()?.let { "${it}ª" } ?: "—"} |")
            }
            appendLine()
        }

        if (acc.gears.isNotEmpty()) {
            appendLine("## Por marcha (em movimento)")
            appendLine()
            appendLine("| Marcha | Tempo | Consumo | Rotação média | rpm por km/h (baixo · mediana) | Tempo patinando |")
            appendLine("|---|---|---|---|---|---|")
            for ((g, a) in acc.gears) {
                val sl = acc.slip(g)
                val ratio = sl?.let { "${n(it.first, "", 1)} · ${n(it.second, "", 1)}" } ?: "—"
                val slipping = sl?.let { Formato.numero(100.0 * it.third, 0) + "%" } ?: "—"
                appendLine("| ${g}ª | ${duration(a.ms)} | ${n(a.kmPerLiter(), "km/L")} | ${n(a.rpm(), "rpm")} | $ratio | $slipping |")
            }
            appendLine()
            appendLine(
                "Conversor de torque: com o pé no acelerador a partir de ${Formato.numero(SLIP_MIN_KMH, 0)} km/h, " +
                    "\"baixo\" é a menor relação rotação ÷ velocidade da marcha (10% mais baixos) e \"tempo patinando\" é a parte " +
                    "do tempo com a rotação mais de ${Formato.numero(100 * SLIP_MARGIN, 0)}% acima dela. Patinando, o motor gira " +
                    "mais que o necessário e gasta mais. Em 1ª e 2ª o conversor pode nunca travar.",
            )
            appendLine()
        }

        appendLine("## Códigos de falha do motor")
        appendLine()
        val start = acc.dtcsAtStart
        if (start == null) {
            appendLine("Não foram lidos nesta gravação.")
        } else {
            val atStart = start.flatMap { (mode, codes) -> codes.map { "$it (${if (mode == "07") "pendente" else "armazenado"})" } }
            appendLine("No começo: ${if (atStart.isEmpty()) "nenhum" else atStart.joinToString(", ")}. Leituras na viagem: ${acc.dtcReads}.")
            if (acc.dtcsAppeared.isEmpty()) {
                appendLine("Nenhum código novo durante a gravação.")
            } else {
                appendLine()
                appendLine("| Código | Tipo | Quando | Velocidade | Carga | EGR comandada | Motor |")
                appendLine("|---|---|---|---|---|---|---|")
                for (d in acc.dtcsAppeared) {
                    val at = "+" + duration(d.tMs - (acc.firstMs ?: d.tMs))
                    appendLine(
                        "| ${d.code} | ${if (d.mode == "07") "pendente" else "armazenado"} | $at | ${n(d.speedKmh, "km/h")} | " +
                            "${n(d.loadPct, "%")} | ${n(d.egrPct, "%")} | ${n(d.coolantC, "°C")} |",
                    )
                }
                appendLine()
                appendLine("\"Quando\" é o tempo desde o começo da gravação; o código pode ter surgido até alguns minutos antes da leitura.")
            }
        }
        appendLine()

        appendLine("## EGR por faixa")
        appendLine()
        val egr = used.filter { acc.bands.getValue(it).egrN > 0 }
        if (egr.isEmpty()) {
            appendLine("Sem leituras da EGR (PIDs 2C e 2D) nesta gravação.")
        } else {
            appendLine("| Faixa | Abertura comandada média | Tempo com a EGR aberta | Erro médio com a EGR aberta |")
            appendLine("|---|---|---|---|")
            for (band in egr) {
                val b = acc.bands.getValue(band)
                val err = if (b.egrErrN == 0) "—" else n(b.egrErrAbsSum / b.egrErrN, "%", 0)
                appendLine("| ${band.label} | ${n(b.egrSum / b.egrN, "%", 0)} | ${pct(b.egrOpenN, b.egrN)} | $err |")
            }
            appendLine()
            appendLine("\"Aberta\" é comando a partir de ${Formato.numero(EGR_OPEN_PCT, 0)}%. O erro (PID 2D) é a diferença entre a posição real")
            appendLine("e a comandada, contado só com a EGR aberta: erro alto e constante sugere válvula que não obedece. Ele não")
            appendLine("confirma nem descarta o P2426, que é o circuito da válvula de arrefecimento (bypass do radiador da EGR).")
        }
        appendLine()

        appendLine("## Pé no fundo (carga a partir de ${Formato.numero(FULL_LOAD_PCT, 0)}%)")
        appendLine()
        val full = acc.fullLoad()
        if (full == null) {
            appendLine(
                "Sem leituras suficientes (${acc.fullLoadLambdas.size} de ${MIN_FULL_LOAD_SAMPLES}). Uma retomada forte, " +
                    "com o pé no fundo por alguns segundos, já basta.",
            )
        } else {
            appendLine(
                "${acc.fullLoadLambdas.size} leituras: λ ${n(full.first, "", 2)} nos 10% mais baixos, mediana ${n(full.second, "", 2)}. " +
                    "Perto de 1,2–1,4 a central já põe o diesel que o ar permite; bem acima disso, ela limita o diesel " +
                    "(margem de potência, não de economia).",
            )
        }
        appendLine()

        appendLine("## Sensores (valem para comparar antes e depois)")
        appendLine()
        val boost = acc.bands.values.any { it.boostN > 0 }
        appendLine("| Faixa | Fluxo de ar (MAF) | ${if (boost) "Turbo" else "Coletor (absoluta)"} | Rail |")
        appendLine("|---|---|---|---|")
        for (band in used) {
            val b = acc.bands.getValue(band)
            val maf = if (b.mafN == 0) null else b.mafSum / b.mafN
            val map = if (boost) b.boostSum.takeIf { b.boostN > 0 }?.let { it / b.boostN / 100.0 }
            else if (b.mapN == 0) null else b.mapSum / b.mapN / 100.0
            val rail = if (b.railN == 0) null else b.railSum / b.railN / 100.0
            appendLine("| ${band.label} | ${n(maf, "g/s")} | ${n(map, "bar", 2)} | ${n(rail, "bar", 0)} |")
        }
    }
}
