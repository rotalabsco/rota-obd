package co.rotalabs.obd.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/**
 * O que o app envia à RotaLabs quando a pessoa aceita (decisão 21, spec 0045 do site).
 *
 * Regra: o envio é montado campo a campo, só com o que está escrito aqui. Nada é copiado da Garagem ou
 * da sessão por inteiro, então um campo novo no app (ex.: a placa) nunca vai junto por engano. O servidor
 * (`workers/obd-coleta/src/esquema.ts`, no repositório do site) recusa qualquer campo fora desta lista.
 *
 * Nunca vão: placa, chassi completo, abastecimentos, manutenções, vencimentos, nome ou endereço do
 * adaptador, data e hora das leituras, localização.
 */
object Contribution {
    /** Versão do termo que a pessoa aceitou. Mudou o que é enviado, sobe aqui e no servidor, e o app pergunta de novo. */
    const val TERM = 1
    const val FORMAT = 1
    const val ENDPOINT = "https://obd.rotalabs.co"
    const val PRIVACY_URL = "https://rotalabs.co/br/labs/rota-obd/privacidade"

    /** Amostras por envio; viagem maior vai em partes. Os mesmos limites estão no servidor. */
    const val MAX_SAMPLES = 10_000
    const val MAX_PARTS = 15
    /** Tamanho aproximado do JSON de uma parte: fica bem abaixo dos 4 MB que o servidor abre. */
    const val MAX_PART_CHARS = 1_500_000
    /** Viagem mais curta que isto não é enviada. */
    const val MIN_TRIP_S = 600

    const val TYPE_BASIC = "basico"
    const val TYPE_TRIP = "viagem"

    /** O que a pessoa escolheu. Vale só para a versão do termo em que aceitou. */
    data class Consent(val basic: Boolean = false, val trips: Boolean = false, val term: Int = 0, val acceptedOn: String = "") {
        val sendsBasic: Boolean get() = basic && term == TERM
        /** As viagens só fazem sentido junto com os dados do carro. */
        val sendsTrips: Boolean get() = sendsBasic && trips
    }

    /** Número da instalação e o segredo que permite apagar o que ela enviou. Sorteados no aparelho. */
    data class Identity(val installation: String, val secret: String) {
        val secretHash: String get() = sha256(secret.toByteArray())
    }

    data class App(val version: String, val build: Long, val android: String, val device: String)

    private val VIN_CHARS = Regex("^[A-HJ-NPR-Z0-9]+$")
    private val DTC = Regex("^[PCBU][0-9A-F]{4}$")
    private val REQUEST = Regex("^(01[0-9A-F]{2}|21[0-9A-F]{2}|22[0-9A-F]{4})$")
    private val HEX = Regex("^[0-9A-F]*$")
    private val TRANSMISSIONS = listOf("Manual", "Automático")
    private val DTC_MODES = listOf("03", "07", "0A")

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun cleanVin(vin: String?): String = vin.orEmpty().trim().uppercase().filter { it.isLetterOrDigit() }

    /** Os 11 primeiros caracteres do chassi: fabricante, modelo, ano e fábrica. O número de série fica de fora. */
    fun vin11(vin: String?): String? = cleanVin(vin).take(11).takeIf { it.isNotEmpty() && VIN_CHARS.matches(it) }

    /**
     * Tira o número de série do chassi de uma resposta crua. Algumas centrais repetem o chassi dentro dos
     * dados do fabricante (serviços 21 e 22); só o app sabe qual é o chassi, então é aqui que ele sai.
     */
    fun scrubVin(hex: String, vin: String?): String {
        val out = StringBuilder(hex.uppercase())
        val serial = cleanVin(vin).drop(11)
        if (serial.length >= 4) {
            val needle = serial.toByteArray().joinToString("") { "%02X".format(it.toInt() and 0xFF) }
            var i = out.indexOf(needle)
            while (i >= 0) {
                if (i % 2 == 0) mask(out, i, needle.length)
                i = out.indexOf(needle, i + if (i % 2 == 0) needle.length else 1)
            }
        }
        // Chassi que o app não conhece (a central não respondeu ao pedido do chassi): qualquer sequência de
        // exatamente 17 bytes com cara de chassi perde os 6 últimos. Em dado comum isso praticamente não acontece.
        var run = 0
        var b = 0
        while (b + 1 < out.length) {
            val c = (Character.digit(out[b], 16) shl 4) or Character.digit(out[b + 1], 16)
            val vinChar = c in 0x30..0x39 || (c in 0x41..0x5A && c != 0x49 && c != 0x4F && c != 0x51)
            if (vinChar) run++ else { if (run == 17) mask(out, b - 12, 12); run = 0 }
            b += 2
        }
        if (run == 17) mask(out, b - 12, 12)
        return out.toString()
    }

    private fun mask(out: StringBuilder, from: Int, length: Int) {
        for (k in from until from + length step 2) { out[k] = '2'; out[k + 1] = 'A' }
    }

    private fun printable(s: String, max: Int): String? =
        s.filter { it.code in 0x20..0x7E }.trim().take(max).takeIf { it.isNotEmpty() }

    private fun text(s: String, max: Int): String? = s.trim().take(max).takeIf { it.isNotEmpty() }

    private fun number(d: Double?, min: Double, max: Double): Double? = d?.takeIf { it.isFinite() && it in min..max }

    /** Só chaves com valor: o servidor não aceita `null`. */
    private fun fields(vararg pairs: Pair<String, Any?>): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for ((k, v) in pairs) if (v != null) out[k] = v
        return out
    }

    fun carFields(v: Vehicle, ecuName: String? = null): Map<String, Any> = fields(
        "marca" to text(v.make, 40),
        "modelo" to text(v.model, 60),
        "ano" to v.year?.takeIf { it in 1950..2100 },
        "motor" to text(v.engine, 60),
        "combustivel" to v.fuel.takeIf { it in Fuels.all },
        "cilindradaL" to number(v.displacementL, 0.0, 20.0),
        "cambio" to v.transmission.takeIf { it in TRANSMISSIONS },
        "calibracao" to printable(v.calibration, 40),
        "ecu" to ecuName?.let { printable(it, 40) },
        "chassi11" to vin11(v.vin),
    )

    fun fuelMode(m: FuelModel?): String = when (m) {
        null -> "nenhum"
        is FuelModel.FuelRate -> "vazao"
        is FuelModel.DieselLoad -> "diesel-perfil"
        is FuelModel.Maf -> "maf"
        is FuelModel.SpeedDensity -> "coletor"
    }

    private fun envelope(
        type: String, id: Identity, consent: Consent, today: String, app: App, adapter: AdapterInfo?, vehicle: Vehicle, ecuName: String?,
    ): LinkedHashMap<String, Any> {
        val out = LinkedHashMap<String, Any>()
        out["v"] = FORMAT
        out["tipo"] = type
        out["instalacao"] = id.installation
        out["termo"] = consent.term
        out["aceitoEm"] = consent.acceptedOn
        out["enviadoEm"] = today
        out["segredoHash"] = id.secretHash
        out["app"] = fields(
            "versao" to (text(app.version, 30) ?: "?"), "build" to app.build.coerceIn(0, 10_000_000),
            "android" to text(app.android, 20), "aparelho" to text(app.device, 60),
        )
        // Do adaptador vão a versão do chip e o protocolo. O nome e o endereço Bluetooth não.
        adapter?.let { out["adaptador"] = fields("versao" to text(it.version, 60), "protocolo" to text(it.protocol, 20)) }
        out["carro"] = carFields(vehicle, ecuName)
        return out
    }

    /**
     * Dados básicos: o carro e o que a Descoberta leu. [estimatedKmL] é a média que o app calculou e
     * [tankKmL] a média medida no tanque (abastecimentos): só os dois números, nunca os abastecimentos.
     */
    fun basic(
        id: Identity, consent: Consent, today: String, app: App, adapter: AdapterInfo?, vehicle: Vehicle,
        model: FuelModel?, estimatedKmL: Double?, tankKmL: Double?, reports: List<Discovery.ModuleReport>,
    ): Map<String, Any> {
        val ecu = reports.firstOrNull { it.module == Modules.ENGINE }?.info?.get("Nome da ECU")
        val vin = vehicle.vin.ifBlank { reports.firstNotNullOfOrNull { it.info["VIN"] }.orEmpty() }
        val out = envelope(TYPE_BASIC, id, consent, today, app, adapter, vehicle.copy(vin = vin), ecu)
        out["consumo"] = fields(
            "modo" to fuelMode(model),
            "estimadoKmL" to number(estimatedKmL, 0.0, 200.0),
            "tanqueKmL" to number(tankKmL, 0.0, 200.0),
        )
        out["modulos"] = reports.take(8).map { r ->
            fields(
                "id" to r.module.id,
                "nome" to text(r.module.name, 30),
                "pids" to r.supportedPids.filter { it in 0..255 }.take(256),
                "leituras" to r.pidValues.entries.mapNotNull { (pid, v) -> number(v, -1e9, 1e9)?.let { "%02X".format(pid) to it } }.take(256).toMap(),
                "falhas" to r.dtcs.filter { it.mode in DTC_MODES && it.codes != null }
                    .associate { d -> d.mode to d.codes!!.filter(DTC::matches).take(200) },
                "lids" to r.lids.mapNotNull { l ->
                    val ok = l.result as? ObdResult.Ok ?: return@mapNotNull null
                    val hex = ok.hex.takeIf { it.length <= 8192 && HEX.matches(it.uppercase()) } ?: return@mapNotNull null
                    "21%02X".format(l.lid and 0xFF) to scrubVin(hex, vin)
                }.take(512).toMap(),
            )
        }
        return out
    }

    /** Leituras de uma viagem, guardadas em memória enquanto ela é gravada. Só entram os serviços 01, 21 e 22. */
    class TripSamples(private val limit: Int = MAX_SAMPLES * MAX_PARTS) {
        internal class Series(val module: String, val request: String, val raw: Boolean) {
            val t = ArrayList<Int>()
            val v = ArrayList<Double>()
            val h = ArrayList<String>()
        }

        internal val series = LinkedHashMap<String, Series>()
        var size = 0
            private set

        private fun slot(module: String, request: String, raw: Boolean, tMs: Long): Series? {
            if (size >= limit || tMs < 0 || tMs > 24L * 3600 * 1000) return null
            if (!REQUEST.matches(request) || module.length != 3) return null
            size++
            return series.getOrPut("$module/$request/$raw") { Series(module, request, raw) }.also { it.t.add(tMs.toInt()) }
        }

        /** [tMs]: milissegundos desde o começo da viagem. A data e a hora não são guardadas. */
        @Synchronized
        fun addValue(tMs: Long, module: String, request: String, value: Double) {
            if (!value.isFinite() || value < -1e9 || value > 1e9) return
            slot(module, request, false, tMs)?.v?.add(value)
        }

        @Synchronized
        fun addHex(tMs: Long, module: String, request: String, hex: String) {
            val up = hex.uppercase()
            if (up.length > 8192 || !HEX.matches(up)) return
            slot(module, request, true, tMs)?.h?.add(up)
        }
    }

    /**
     * A viagem em uma ou mais partes. Cada parte leva uma fatia de cada série (o começo de todas na
     * primeira, e assim por diante), para as partes ficarem pequenas e na ordem do tempo.
     */
    fun trip(
        id: Identity, consent: Consent, today: String, app: App, adapter: AdapterInfo?, vehicle: Vehicle,
        samples: TripSamples, durationS: Long, tripId: String,
    ): List<Map<String, Any>> = synchronized(samples) {
        val all = samples.series.values.filter { it.t.isNotEmpty() }
        if (all.isEmpty()) return emptyList()
        val chars = all.sumOf { s -> s.t.size * 8L + s.v.size * 12L + s.h.sumOf { it.length + 3L } }
        // Cada série é fatiada por conta própria, então uma parte pode passar da média em até uma leitura por
        // série: a conta já desconta essa folga, para nenhuma parte estourar o limite do servidor.
        val room = (MAX_SAMPLES - all.size).coerceAtLeast(1)
        val wanted = maxOf((samples.size + room - 1) / room, ((chars + MAX_PART_CHARS - 1) / MAX_PART_CHARS).toInt(), 1)
        val parts = minOf(wanted, MAX_PARTS)
        (0 until parts).mapNotNull { k ->
            // Com mais partes do que o limite, o fim da viagem fica de fora.
            val slices = all.mapNotNull { s ->
                val from = (s.t.size.toLong() * k / wanted).toInt()
                val to = (s.t.size.toLong() * (k + 1) / wanted).toInt()
                if (to <= from) return@mapNotNull null
                fields(
                    "m" to s.module, "r" to s.request, "t" to s.t.subList(from, to).toList(),
                    "v" to if (s.raw) null else s.v.subList(from, to).toList(),
                    "h" to if (s.raw) s.h.subList(from, to).map { scrubVin(it, vehicle.vin) } else null,
                )
            }
            if (slices.isEmpty()) return@mapNotNull null
            val out = envelope(TYPE_TRIP, id, consent, today, app, adapter, vehicle, null)
            out["viagem"] = fields(
                "id" to tripId, "parte" to k + 1, "partes" to parts,
                "duracaoS" to durationS.coerceIn(0, 24L * 3600), "series" to slices,
            )
            out
        }
    }

    fun json(envio: Map<String, Any>): String = Json.obj(envio)

    fun gzip(json: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.toByteArray()) }
        return out.toByteArray()
    }

    /**
     * O envio em texto legível, para a tela "Ver o próximo envio": o mesmo conteúdo de [json], inteiro,
     * só com quebras de linha e recuo. Nada é resumido nem escondido.
     */
    fun readable(v: Any?, indent: String = ""): String = when (v) {
        is Map<*, *> -> if (v.isEmpty()) "{}" else v.entries.joinToString(",\n", "{\n", "\n$indent}") { (k, x) ->
            "$indent  ${Json.str(k.toString())}: ${readable(x, "$indent  ")}"
        }
        is Collection<*> -> when {
            v.isEmpty() -> "[]"
            v.first() is Map<*, *> -> v.joinToString(",\n", "[\n", "\n$indent]") { "$indent  ${readable(it, "$indent  ")}" }
            else -> Json.value(v)
        }
        else -> Json.value(v)
    }

    /** O que fazer com um envio da fila depois da resposta do servidor ([code] null: sem internet). */
    enum class Outcome { SENT, RETRY, DROP }

    /**
     * Sem internet, servidor fora do ar ou limite do dia: tenta de novo depois. Qualquer outra recusa
     * (formato, termo antigo, instalação apagada) é definitiva: o envio sai da fila, senão ela nunca esvazia.
     */
    fun outcome(code: Int?): Outcome = when {
        code == null -> Outcome.RETRY
        code in 200..299 -> Outcome.SENT
        code == 408 || code == 429 || code >= 500 -> Outcome.RETRY
        else -> Outcome.DROP
    }

    /** Fila de envios no aparelho: o carro quase nunca tem internet na hora da leitura. */
    class Queue(private val dir: File, private val maxBytes: Long = 20L * 1024 * 1024) {
        private fun files(): List<File> = dir.listFiles { f -> f.name.endsWith(".json.gz") }?.sortedBy { it.name }.orEmpty()

        @Synchronized
        fun pending(): List<File> = files()

        /** Guarda o envio já comprimido. Conteúdo repetido não entra duas vezes. Cheia, solta os mais antigos. */
        @Synchronized
        fun add(type: String, json: String, now: Long): Boolean {
            dir.mkdirs()
            val hash = sha256(json.toByteArray()).take(16)
            if (files().any { it.name.endsWith("-$hash.json.gz") }) return false
            val bytes = gzip(json)
            if (bytes.size > maxBytes) return false
            File(dir, "%013d-%s-%s.json.gz".format(now, type, hash)).writeBytes(bytes)
            var total = files().sumOf { it.length() }
            for (f in files()) {
                if (total <= maxBytes) break
                total -= f.length()
                f.delete()
            }
            return true
        }

        /** Esvazia a fila; com [type], só os envios daquele tipo (ao desligar um dos interruptores). */
        @Synchronized
        fun clear(type: String? = null) {
            files().filter { type == null || it.name.contains("-$type-") }.forEach { it.delete() }
        }
    }
}
