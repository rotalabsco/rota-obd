package co.rotalabs.obd.core

/**
 * Atualização pelo próprio app, a partir dos releases publicados pelo GitHub Actions.
 *
 * Dois canais (veja docs/build-e-ci.md):
 * - [Channel.STABLE]: o último release estável (`releases/latest`), criado por uma tag `vX.Y.Z`. É o padrão.
 * - [Channel.TEST]: a release `latest`, recriada a cada push na main. Para quem quer testar antes.
 *
 * O título de todo release traz "#N", o número do build, o mesmo usado como versionCode. Basta comparar os dois.
 */
object UpdateCheck {
    private const val REPO_API = "https://api.github.com/repos/rotalabsco/rota-obd/releases"

    enum class Channel(val api: String, val asset: String) {
        STABLE("$REPO_API/latest", "rota-obd.apk"),
        TEST("$REPO_API/tags/latest", "rota-obd-debug.apk"),
    }

    data class Release(
        val build: Int, val apkUrl: String, val sizeBytes: Long?, val publishedAt: String?, val notes: String? = null,
        /** "1.0.0" nos releases estáveis (a tag sem o "v"); null na versão de teste. */
        val version: String? = null,
    ) {
        /** "v1.0.0 (build 31)" ou "build 31". */
        val label: String get() = version?.let { "v$it (build $build)" } ?: "build $build"
    }

    /** Linhas "- ..." das notas da release (o que mudou), sem o resto do texto e sem as marcas de Markdown. */
    fun changes(notes: String?): List<String> =
        notes.orEmpty().lines().map { it.trim() }.filter { it.startsWith("- ") }
            .map { it.removePrefix("- ").replace("**", "").replace("`", "").trim() }.filter { it.isNotEmpty() }

    private val buildNumber = Regex("#(\\d+)")
    private val versionTag = Regex("^v(\\d+\\.\\d+(\\.\\d+)?)$")

    /** Lê a resposta da API de releases; null se não houver número de build ou APK do canal. */
    fun parse(json: String, channel: Channel = Channel.TEST): Release? {
        val root = MiniJson.parse(json) as? Map<*, *> ?: return null
        val title = root["name"] as? String ?: return null
        val build = buildNumber.find(title)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val asset = (root["assets"] as? List<*>).orEmpty()
            .filterIsInstance<Map<*, *>>()
            .firstOrNull { it["name"] == channel.asset } ?: return null
        val url = asset["browser_download_url"] as? String ?: return null
        if (!url.startsWith("https://")) return null
        val size = (asset["size"] as? Double)?.toLong()
        val version = (root["tag_name"] as? String)?.let { versionTag.find(it)?.groupValues?.get(1) }
        return Release(build, url, size, root["published_at"] as? String, root["body"] as? String, version)
    }

    fun isNewer(release: Release, installedBuild: Long): Boolean = release.build > installedBuild
}
