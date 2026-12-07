package co.rotalabs.obd.core

/**
 * O que a tela "Dados enviados" diz sobre cada tipo de envio: já saiu, está na fila ou o que falta para
 * sair. Ligar o interruptor não envia nada por si só, e sem isto a pessoa não tinha como saber.
 */
data class SendStatus(
    val basicQueued: Int = 0,
    val tripQueued: Int = 0,
    /** Hora do último envio aceito pelo servidor, por tipo (null: nunca). */
    val basicSentAt: Long? = null,
    val tripSentAt: Long? = null,
    /** Última tentativa que não deu certo, já em texto (null: a última deu certo ou não houve). */
    val problem: String? = null,
) {
    /** [whenText]: formata a hora de um envio ("07/12 às 14:05"). */
    fun basicLine(whenText: (Long) -> String): String = "Dados do carro: " + when {
        basicQueued > 0 -> "na fila, esperando a internet" + (basicSentAt?.let { " (o anterior saiu em ${whenText(it)})" } ?: "") + "."
        basicSentAt != null -> "enviados em ${whenText(basicSentAt)}."
        else -> "ainda não enviados. Falta uma Descoberta completa."
    }

    fun tripLine(tripsOn: Boolean, whenText: (Long) -> String): String = "Viagens: " + when {
        !tripsOn -> "envio desligado."
        tripQueued > 0 -> "$tripQueued ${if (tripQueued == 1) "parte" else "partes"} na fila, esperando a internet."
        tripSentAt != null -> "última enviada em ${whenText(tripSentAt)}."
        else -> "nenhuma enviada ainda. Sai uma por dia, de 10 minutos ou mais, na vez seguinte em que o app abrir."
    }

    companion object {
        /** Conta a fila pelo nome dos arquivos (`<hora>-<tipo>-<hash>.json.gz`). */
        fun queued(names: List<String>, type: String): Int = names.count { it.contains("-$type-") }

        /** [code]: resposta do servidor; null quando não deu para falar com ele. */
        fun problem(code: Int?, whenText: String): String? = when (Contribution.outcome(code)) {
            Contribution.Outcome.SENT -> null
            Contribution.Outcome.RETRY ->
                if (code == null) "Sem internet às $whenText: o envio fica na fila e sai sozinho depois."
                else "O servidor não aceitou agora (código $code, às $whenText): o envio fica na fila e sai sozinho depois."
            Contribution.Outcome.DROP -> "O servidor recusou um envio (código $code, às $whenText) e ele foi descartado."
        }
    }
}
