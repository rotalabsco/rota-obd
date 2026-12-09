package co.rotalabs.obd.android

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Uma linha por início do app, guardada em arquivo: o Registro da tela morre com o processo, e é esta
 * lista que mostra se a central chamou o app ao ligar (e por qual caminho). Vai na exportação.
 *
 * Cada linha diz também há quanto tempo a central está ligada e há quanto tempo o app está vivo. É isso
 * que separa os dois jeitos de a central "desligar": se ela reinicia de verdade, o tempo ligada é curto;
 * se só dorme, ele passa de dias, e um app recém-aberto quer dizer que ela matou o app ao dormir.
 */
object StartLog {
    const val FILE = "inicios.txt"
    private const val KEEP = 60

    const val BOOT = "a central ligou"
    const val UPDATED = "o app foi atualizado"
    const val RESTARTED = "o Android religou o serviço"
    const val SCREEN = "aberto na tela"
    const val BLUETOOTH = "um aparelho Bluetooth conectou à central"
    const val QUICKBOOT = "a central acordou (aviso de inicialização rápida)"

    /** "3 d 4 h", "2 h 05 min", "45 s". */
    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val d = s / 86_400
        val h = s % 86_400 / 3_600
        val m = s % 3_600 / 60
        return when {
            d > 0 -> "$d d $h h"
            h > 0 -> "$h h %02d min".format(m)
            m > 0 -> "$m min"
            else -> "$s s"
        }
    }

    fun file(context: Context) = File(context.filesDir, FILE)

    @Synchronized
    fun add(context: Context, trigger: String) {
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
            val now = SystemClock.elapsedRealtime()
            val line = "$stamp · $trigger · central ligada há ${duration(now)} · app vivo há ${duration(now - Process.getStartElapsedRealtime())}" +
                " · ${Build.BRAND} ${Build.MODEL} · ${Build.DISPLAY} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            val f = file(context)
            val lines = (if (f.exists()) f.readLines() else emptyList()) + line
            f.writeText(lines.takeLast(KEEP).joinToString("\n", postfix = "\n"))
        }
    }

    fun recent(context: Context, n: Int): List<String> =
        runCatching { file(context).takeIf { it.exists() }?.readLines()?.takeLast(n) }.getOrNull().orEmpty()
}
