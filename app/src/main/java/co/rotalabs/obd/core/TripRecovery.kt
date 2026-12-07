package co.rotalabs.obd.core

/**
 * Viagem que ficou sem fim: na central multimídia o app morre junto com a ignição, então o passo
 * "viagem" quase nunca chega ao marcador de fim. Sem ele não saía o relatório de eficiência nem o envio.
 *
 * As leituras já estão no arquivo da sessão. Na abertura seguinte o app acha a viagem aberta, refaz o
 * relatório e o envio a partir do arquivo e grava o marcador de fim que faltou (é ele que impede de
 * fechar a mesma viagem duas vezes).
 */
object TripRecovery {
    const val STEP = "viagem"
    /** A mesma regra da gravação normal: vale como viagem se gravou ao menos 1 minuto. */
    const val MIN_RECORDED_MS = 60_000L

    private val tsField = Regex("\"ts\":(\\d+)")
    private val tMsField = Regex("\"t_ms\":(\\d+)")

    /**
     * A viagem aberta de uma sessão. [startLine]: índice da linha do marcador de início; [startTs] e
     * [lastTs]: relógio do aparelho no início e na última linha inteira; [lastTMs]: o `t_ms` dessa linha.
     */
    data class Open(val startLine: Int, val startTs: Long, val lastTs: Long, val lastTMs: Long) {
        val durationMs: Long get() = (lastTs - startTs).coerceAtLeast(0)
        val recorded: Boolean get() = durationMs >= MIN_RECORDED_MS
    }

    /** Uma linha cortada no meio (a energia caiu durante a escrita) não fecha com chave: é ignorada. */
    private fun whole(line: String) = line.startsWith("{") && line.endsWith("}")

    /** A última viagem da sessão, se ela começou e não tem marcador de fim. */
    fun open(lines: Sequence<String>): Open? {
        var start: Pair<Int, Long>? = null
        var lastTs = 0L
        var lastTMs = 0L
        lines.forEachIndexed { i, line ->
            if (!whole(line)) return@forEachIndexed
            val ts = tsField.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: return@forEachIndexed
            lastTs = ts
            tMsField.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let { lastTMs = it }
            val mk = ExportLayout.marker(line) ?: return@forEachIndexed
            if (mk.stepId != STEP) return@forEachIndexed
            start = if (mk.event == ExportLayout.EVENT_START) i to ts else null
        }
        return start?.let { (line, ts) -> Open(line, ts, lastTs, lastTMs) }
    }

    /** As leituras da viagem para o envio, como a gravação ao vivo guardaria: tempo contado do início, sem data. */
    fun samples(lines: Sequence<String>, open: Open): Contribution.TripSamples {
        val out = Contribution.TripSamples()
        lines.drop(open.startLine + 1).forEach { line ->
            if (!whole(line) || !line.contains("\"status\":\"ok\"")) return@forEach
            val pid = line.contains("\"kind\":\"pid\"")
            if (!pid && !line.contains("\"kind\":\"lid_watch\"")) return@forEach
            val m = runCatching { MiniJson.parse(line) as? Map<*, *> }.getOrNull() ?: return@forEach
            val mod = m["mod"] as? String ?: return@forEach
            val req = m["req"] as? String ?: return@forEach
            val t = ((m["ts"] as? Double)?.toLong() ?: return@forEach) - open.startTs
            if (pid) (m["value"] as? Double)?.let { out.addValue(t, mod, req, it) }
            else (m["resp"] as? String)?.let { out.addHex(t, mod, req, it) }
        }
        return out
    }

    /** O relatório de eficiência só com as linhas da viagem. */
    fun report(lines: Sequence<String>, open: Open, refMm3: Double): TripReport.Accumulator =
        TripReport.fromNdjson(lines.drop(open.startLine + 1).filter(::whole), refMm3)

    fun status(open: Open): String = if (open.recorded) "gravado" else "interrompido"

    /** O marcador de fim que faltou, com a hora da última leitura. `recuperado` diz que foi fechado depois. */
    fun endMarker(open: Open): String = Json.obj(
        mapOf(
            "t_ms" to open.lastTMs, "ts" to open.lastTs, "kind" to ExportLayout.MARKER_KIND,
            "event" to ExportLayout.EVENT_END, "step" to STEP, "status" to status(open), "recuperado" to true,
        ),
    )
}
