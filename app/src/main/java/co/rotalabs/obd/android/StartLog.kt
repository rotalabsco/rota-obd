package co.rotalabs.obd.android

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Uma linha por início do app, guardada em arquivo: o Registro da tela morre com o processo, e é esta
 * lista que mostra se a central chamou o app ao ligar (e por qual caminho). Vai na exportação.
 */
object StartLog {
    const val FILE = "inicios.txt"
    private const val KEEP = 60

    const val BOOT = "a central ligou"
    const val UPDATED = "o app foi atualizado"
    const val RESTARTED = "o Android religou o serviço"
    const val SCREEN = "aberto na tela"

    fun file(context: Context) = File(context.filesDir, FILE)

    @Synchronized
    fun add(context: Context, trigger: String) {
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
            val line = "$stamp · $trigger · ${Build.BRAND} ${Build.MODEL} · ${Build.DISPLAY} · Android ${Build.VERSION.SDK_INT}"
            val f = file(context)
            val lines = (if (f.exists()) f.readLines() else emptyList()) + line
            f.writeText(lines.takeLast(KEEP).joinToString("\n", postfix = "\n"))
        }
    }

    fun recent(context: Context, n: Int): List<String> =
        runCatching { file(context).takeIf { it.exists() }?.readLines()?.takeLast(n) }.getOrNull().orEmpty()
}
