package co.rotalabs.obd.android

import co.rotalabs.obd.core.Contribution
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Manda os envios da fila para a RotaLabs e pede para apagar o que já foi enviado.
 * Devolve o código HTTP, ou null quando não deu para falar com o servidor (sem internet).
 */
class ContributionUploader(private val base: String = Contribution.ENDPOINT) {

    private fun open(path: String, method: String): HttpURLConnection =
        (URL(base + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "Rota.OBD")
        }

    /** [file]: o envio já comprimido, como a fila guarda. */
    fun send(file: File): Int? = runCatching {
        val conn = open("/v1/envios", "POST")
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Content-Encoding", "gzip")
            conn.setFixedLengthStreamingMode(file.length())
            conn.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    fun delete(id: Contribution.Identity): Int? = runCatching {
        val conn = open("/v1/instalacoes/${id.installation}", "DELETE")
        try {
            conn.setRequestProperty("Authorization", "Bearer ${id.secret}")
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}
