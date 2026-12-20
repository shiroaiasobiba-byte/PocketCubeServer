package jp.shiroai.pocketcube

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** サーバーの種類（遊び方） */
enum class ServerType(
    val id: String,
    val label: String,
    val desc: String,
    /** MOD やプラグインを入れるフォルダ。バニラは無し */
    val addonDir: String?,
    /** 「MOD」か「プラグイン」か */
    val addonWord: String,
) {
    VANILLA("vanilla", "バニラ", "MODなし。公式のサーバーそのまま", null, "MOD"),
    FORGE("forge", "Forge", "対応しているMODが多い", "mods", "MOD"),
    NEOFORGE("neoforge", "NeoForge", "Forgeから分かれたローダー。主に1.20.2以降", "mods", "MOD"),
    FABRIC("fabric", "Fabric", "軽い。新しいバージョンへの対応が早い", "mods", "MOD"),
    QUILT("quilt", "Quilt", "Fabric向けのMODもだいたい動く", "mods", "MOD"),
    PAPER("paper", "Paper", "MODではなくプラグインを入れる", "plugins", "プラグイン");

    /** ローダー自体のバージョンを選ぶ種類か（バニラ以外） */
    val hasLoaderVersion get() = this != VANILLA
    val loaderWord get() = if (this == PAPER) "ビルド" else "$label のバージョン"

    companion object {
        fun of(id: String?): ServerType = values().firstOrNull { it.id == id } ?: FORGE
    }
}

/**
 * 各種類で使えるバージョンの一覧を、それぞれの公式の配布元から取る。
 * どれも公開の API / Maven 一覧で、アカウントは要らない。
 */
object Catalog {

    /** 公開するリポジトリの URL（Paper の配布元は User-Agent に連絡先を書くよう求めている） */
    const val REPO_URL = "https://github.com/shiroaiasobiba-byte/PocketCubeServer"
    const val USER_AGENT = "PocketCubeServer/1.0.0 (+$REPO_URL)"

    private const val MOJANG_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    private const val FORGE_MAVEN = "https://maven.minecraftforge.net/net/minecraftforge/forge"
    private const val FORGE_PROMOS = "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json"
    private const val NEO_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"
    private const val FABRIC_META = "https://meta.fabricmc.net/v2"
    private const val QUILT_META = "https://meta.quiltmc.org/v3"
    const val QUILT_INSTALLER = "https://quiltmc.org/api/v1/download-latest-installer/java-universal"
    private const val PAPER_FILL = "https://fill.papermc.io/v3/projects/paper"

    /** Termux にある Java（17 は動作確認済み。21・25 は同じ作りのパッケージだがまだ試していない） */
    val TESTED_JAVA = setOf(17)

    // ---- バージョン番号のあつかい ----

    /** "1.20.1" → [1,20,1]、"26.1.2" → [26,1,2]。プレリリースなどは数字の部分だけ見る */
    fun key(v: String): List<Int> = v.split('.', '-', '_', '+').takeWhile { it.toIntOrNull() != null }.map { it.toInt() }

    fun compare(a: String, b: String): Int {
        val ka = key(a); val kb = key(b)
        for (i in 0 until maxOf(ka.size, kb.size)) {
            val d = (ka.getOrElse(i) { 0 }) - (kb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    /** このアプリで扱うのは 1.18 以降（Java 17 以上で動くもの） */
    fun isSupported(mc: String): Boolean = compare(mc, "1.18") >= 0 && isRelease(mc)

    fun isRelease(v: String): Boolean = Regex("^\\d+(\\.\\d+){1,2}$").matches(v)

    /** そのバージョンに必要な Java */
    fun javaFor(mc: String): Int = when {
        compare(mc, "26") >= 0 -> 25
        compare(mc, "1.20.5") >= 0 -> 21
        else -> 17
    }

    // ---- 一覧の取得 ----

    /** 選べる Minecraft のバージョン（新しい順、正式リリースのみ、1.18 以降） */
    fun gameVersions(type: ServerType): List<String> {
        val list: List<String> = when (type) {
            ServerType.VANILLA -> {
                val arr = getJson(MOJANG_MANIFEST).getJSONArray("versions")
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .filter { it.optString("type") == "release" }.map { it.getString("id") }
            }
            ServerType.PAPER -> {
                val groups = getJson(PAPER_FILL).getJSONObject("versions")
                groups.keys().asSequence().flatMap { g ->
                    val a = groups.getJSONArray(g); (0 until a.length()).map { a.getString(it) }.asSequence()
                }.toList()
            }
            ServerType.FABRIC -> stableVersions(getJsonArray("$FABRIC_META/versions/game"))
            ServerType.QUILT -> stableVersions(getJsonArray("$QUILT_META/versions/game"))
            ServerType.FORGE -> mavenVersions("$FORGE_MAVEN/maven-metadata.xml").map { it.substringBefore('-') }
            ServerType.NEOFORGE -> mavenVersions("$NEO_MAVEN/maven-metadata.xml").filter { !isNeoPreview(it) }.mapNotNull { neoToMc(it) }
        }
        return list.filter { isSupported(it) }.distinct().sortedWith { a, b -> compare(b, a) }
    }

    data class Loaders(val versions: List<String>, val recommended: String?)

    /** ローダー（Forge 本体など）のバージョン一覧と、おすすめ */
    fun loaderVersions(type: ServerType, mc: String): Loaders = when (type) {
        ServerType.VANILLA -> Loaders(emptyList(), null)
        ServerType.FORGE -> {
            val vs = mavenVersions("$FORGE_MAVEN/maven-metadata.xml")
                .filter { it.startsWith("$mc-") }.map { it.removePrefix("$mc-") }
                .filter { !it.contains('-') }
                .sortedWith { a, b -> compare(b, a) }
            val rec = try {
                val promos = getJson(FORGE_PROMOS).getJSONObject("promos")
                promos.optString("$mc-recommended").ifEmpty { promos.optString("$mc-latest") }.ifEmpty { null }
            } catch (e: Exception) { null }
            Loaders(vs, rec ?: vs.firstOrNull())
        }
        ServerType.NEOFORGE -> {
            val vs = mavenVersions("$NEO_MAVEN/maven-metadata.xml").filter { !isNeoPreview(it) && neoToMc(it) == mc }
                .sortedWith { a, b -> compare(b, a).let { c -> if (c != 0) c else a.length - b.length } }
            Loaders(vs, vs.firstOrNull { !it.contains("beta") } ?: vs.firstOrNull())
        }
        ServerType.FABRIC -> {
            val arr = getJsonArray("$FABRIC_META/versions/loader/$mc")
            val items = (0 until arr.length()).map { arr.getJSONObject(it).getJSONObject("loader") }
            val vs = items.map { it.getString("version") }
            Loaders(vs, items.firstOrNull { it.optBoolean("stable", false) }?.getString("version") ?: vs.firstOrNull())
        }
        ServerType.QUILT -> {
            val arr = getJsonArray("$QUILT_META/versions/loader/$mc")
            val vs = (0 until arr.length()).map { arr.getJSONObject(it).getJSONObject("loader").getString("version") }
            Loaders(vs, vs.firstOrNull { !it.contains("beta") && !it.contains("rc") && !it.contains("pre") } ?: vs.firstOrNull())
        }
        ServerType.PAPER -> {
            val arr = getJsonArray("$PAPER_FILL/versions/$mc/builds")
            val builds = (0 until arr.length()).map { arr.getJSONObject(it) }
            val ids = builds.map { it.get("id").toString() }.sortedByDescending { it.toIntOrNull() ?: 0 }
            val stable = builds.filter { it.optString("channel").uppercase() in setOf("STABLE", "RECOMMENDED") }
                .maxByOrNull { it.optInt("id") }?.get("id")?.toString()
            Loaders(ids, stable ?: ids.firstOrNull())
        }
    }

    /**
     * NeoForge のバージョンから Minecraft のバージョンを出す。
     * 21.1.77 → 1.21.1、20.4.200 → 1.20.4、21.0.10 → 1.21、26.1.2.76 → 26.1.2、26.1.0.10-beta → 26.1
     */
    fun neoToMc(neo: String): String? {
        val k = key(neo)
        if (k.size < 3) return null
        return if (k[0] >= 26) {
            if (k.size < 4) null else if (k[2] == 0) "${k[0]}.${k[1]}" else "${k[0]}.${k[1]}.${k[2]}"
        } else {
            if (k[1] == 0) "1.${k[0]}" else "1.${k[0]}.${k[1]}"
        }
    }

    /** スナップショット向けなどの試作版（alpha・snapshot・pre・rc）。beta は正式版の前の普通の版なので残す */
    private fun isNeoPreview(v: String): Boolean {
        val l = v.lowercase()
        return listOf("alpha", "snapshot", "pre", "rc").any { l.contains(it) }
    }

    // ---- ダウンロード先 ----

    fun forgeInstallerUrl(mc: String, v: String) = "$FORGE_MAVEN/$mc-$v/forge-$mc-$v-installer.jar"
    fun neoInstallerUrl(v: String) = "$NEO_MAVEN/$v/neoforge-$v-installer.jar"

    fun fabricLauncherUrl(mc: String, loader: String): String {
        val installer = try {
            val arr = getJsonArray("$FABRIC_META/versions/installer")
            val items = (0 until arr.length()).map { arr.getJSONObject(it) }
            (items.firstOrNull { it.optBoolean("stable", false) } ?: items.first()).getString("version")
        } catch (e: Exception) {
            "1.1.0"
        }
        return "$FABRIC_META/versions/loader/$mc/$loader/$installer/server/jar"
    }

    /** Paper のビルドの jar の URL と SHA-256 */
    fun paperDownload(mc: String, build: String): Pair<String, String?> {
        val arr = getJsonArray("$PAPER_FILL/versions/$mc/builds")
        val b = (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.get("id").toString() == build }
            ?: throw IllegalStateException("Paper $mc のビルド $build が見つかりません")
        val d = b.getJSONObject("downloads").getJSONObject("server:default")
        val sha = d.optJSONObject("checksums")?.optString("sha256")?.ifEmpty { null }
        return d.getString("url") to sha
    }

    /** 公式サーバー jar の URL と SHA-1（Mojang の一覧から） */
    fun vanillaDownload(mc: String): Pair<String, String?> {
        val arr = getJson(MOJANG_MANIFEST).getJSONArray("versions")
        val entry = (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.getString("id") == mc }
            ?: throw IllegalStateException("Mojang の一覧に $mc がありません")
        val server = getJson(entry.getString("url")).getJSONObject("downloads").getJSONObject("server")
        return server.getString("url") to server.optString("sha1").ifEmpty { null }
    }

    // ---- 通信 ----

    /** 配布元が 200 以外を返したとき */
    class HttpError(val code: Int, val url: String) : java.io.IOException("HTTP $code: $url")

    /** 通信や読み込みの失敗を、画面に出す短い日本語にする */
    fun friendlyError(e: Throwable): String {
        var c: Throwable? = e
        while (c != null) {
            when (c) {
                is java.net.UnknownHostException -> return "ネットにつながっていないようです。Wi-Fi やモバイル通信を確かめてください。"
                is java.net.SocketTimeoutException -> return "配布元からの返事がありませんでした。少し待ってからやり直してください。"
                is java.net.ConnectException, is java.net.NoRouteToHostException -> return "配布元につながりませんでした。ネットの状態を確かめてください。"
                is javax.net.ssl.SSLException -> return "安全な接続ができませんでした。端末の日時が合っているか確かめてください。"
                is HttpError -> return when (c.code) {
                    404 -> "配布元にこのバージョンがありませんでした（404）。"
                    429 -> "配布元が混んでいます（429）。少し待ってからやり直してください。"
                    in 500..599 -> "配布元で問題が起きているようです（${c.code}）。しばらくしてからやり直してください。"
                    else -> "配布元がエラーを返しました（${c.code}）。"
                }
                is org.json.JSONException -> return "配布元から思っていない形の返事が来ました。アプリの更新が必要かもしれません。"
            }
            c = c.cause
        }
        return "読み込めませんでした（${e.message ?: e.javaClass.simpleName}）"
    }

    private fun stableVersions(arr: JSONArray): List<String> =
        (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optBoolean("stable", true) }.map { it.getString("version") }

    private fun mavenVersions(url: String): List<String> =
        Regex("<version>([^<]+)</version>").findAll(getText(url)).map { it.groupValues[1].trim() }.toList()

    fun getJson(url: String) = JSONObject(getText(url))
    fun getJsonArray(url: String) = JSONArray(getText(url))

    fun getText(url: String): String {
        val conn = open(url)
        try {
            return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }

    fun open(url: String): HttpURLConnection {
        var u = url
        repeat(5) {
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            if (code in 300..399) {
                // http→https など、別のホストへの転送もたどる
                val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("HTTP $code: $u")
                conn.disconnect()
                u = URL(URL(u), loc).toString()
                return@repeat
            }
            if (code != 200) {
                conn.disconnect()
                throw HttpError(code, u)
            }
            return conn
        }
        throw IllegalStateException("転送が多すぎます: $url")
    }

    /** ダウンロードしてハッシュを確かめる。progress は 0〜1 */
    fun download(url: String, dest: File, sha1: String? = null, sha256: String? = null, progress: (Float) -> Unit = {}) {
        val conn = open(url)
        val total = conn.contentLengthLong
        val md1 = MessageDigest.getInstance("SHA-1")
        val md256 = MessageDigest.getInstance("SHA-256")
        dest.parentFile?.mkdirs()
        val tmp = File(dest.path + ".part")
        var ok = false
        try {
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md1.update(buf, 0, n); md256.update(buf, 0, n)
                        done += n
                        if (total > 0) progress(done.toFloat() / total)
                    }
                }
            }
            if (total > 0 && tmp.length() < total) throw java.io.IOException("ダウンロードが途中で切れました: ${dest.name}")
            ok = true
        } finally {
            conn.disconnect()
            if (!ok) tmp.delete()
        }
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        if (sha1 != null && !hex(md1.digest()).equals(sha1, true)) { tmp.delete(); throw IllegalStateException("チェックサムが一致しません: ${dest.name}") }
        if (sha256 != null && !hex(md256.digest()).equals(sha256, true)) { tmp.delete(); throw IllegalStateException("チェックサムが一致しません: ${dest.name}") }
        dest.delete()
        if (!tmp.renameTo(dest)) throw IllegalStateException("保存できませんでした: ${dest.path}")
    }
}
