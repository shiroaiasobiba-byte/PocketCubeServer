package jp.shiroai.pocketcube

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import org.tukaani.xz.XZInputStream

/**
 * Termux のパッケージ置き場から、Android 向けにビルドされた OpenJDK と
 * それが必要とするライブラリを探してダウンロードする。
 *
 * Termux のパッケージは Android の libc (bionic) 向けにビルドされているので、
 * 普通の Linux 用 JDK と違ってスマホ上でそのまま動く見込みがある。
 */
class TermuxRepo(
    private val log: (String) -> Unit,
    /** .deb の置き場（Packages の Filename はここからの相対パス） */
    private val base: String = MAIN_BASE,
    /** Packages ファイルを探す場所（上から順に試す） */
    private val indexDirs: List<String> = listOf("$MAIN_BASE/dists/stable/main/binary-aarch64"),
) {

    companion object {
        const val MAIN_BASE = "https://packages-cf.termux.dev/apt/termux-main"

        /**
         * Termux User Repository（TUR）。公式に入っていないパッケージの置き場で、
         * playit.gg のエージェント（Android 向けビルド）はここにある。
         * 一覧が取れないときは、同じ一覧が GitHub にも置かれているのでそちらを使う。
         */
        const val TUR_BASE = "https://tur.kcubeterm.com"
        val TUR_INDEX_DIRS = listOf(
            "$TUR_BASE/dists/tur-packages/tur/binary-aarch64",
            "https://raw.githubusercontent.com/termux-user-repository/dists/master/dists/tur-packages/tur/binary-aarch64",
        )
    }

    data class Pkg(
        val name: String,
        val version: String,
        val depends: List<String>,
        val filename: String,
        val sha256: String?,
        val size: Long,
    )

    /** パッケージ一覧 (Packages ファイル) を読み込む */
    fun loadIndex(): Map<String, Pkg> {
        val candidates = indexDirs.flatMap { dir ->
            listOf("Packages", "Packages.xz", "Packages.gz").map { "$dir/$it" }
        }
        var lastError: Exception? = null
        for (url in candidates) {
            val name = url.substringAfterLast('/')
            try {
                log("パッケージ一覧を取得: ${url.removePrefix("https://").substringBefore('/')} の $name")
                val bytes = httpGet(url)
                val raw: InputStream = when {
                    name.endsWith(".xz") -> XZInputStream(ByteArrayInputStream(bytes))
                    name.endsWith(".gz") -> GZIPInputStream(ByteArrayInputStream(bytes))
                    else -> ByteArrayInputStream(bytes)
                }
                val text = raw.bufferedReader().readText()
                val map = parseIndex(text)
                if (map.isNotEmpty()) {
                    log("  ${map.size} 個のパッケージを読み込みました")
                    return map
                }
            } catch (e: Exception) {
                lastError = e
                log("  取得できませんでした: ${e.message}")
            }
        }
        throw IllegalStateException("パッケージ一覧を取得できませんでした", lastError)
    }

    private fun parseIndex(text: String): Map<String, Pkg> {
        val result = HashMap<String, Pkg>()
        for (block in text.split("\n\n")) {
            val fields = HashMap<String, String>()
            var lastKey: String? = null
            for (line in block.lines()) {
                if (line.isEmpty()) continue
                if (line[0] == ' ' || line[0] == '\t') {
                    // 複数行にまたがる値（説明文など）は使わないので読み飛ばす
                    lastKey?.let { fields[it] = fields[it] + "\n" + line.trim() }
                    continue
                }
                val i = line.indexOf(':')
                if (i <= 0) continue
                val key = line.substring(0, i)
                fields[key] = line.substring(i + 1).trim()
                lastKey = key
            }
            val name = fields["Package"] ?: continue
            val filename = fields["Filename"] ?: continue
            result[name] = Pkg(
                name = name,
                version = fields["Version"] ?: "",
                depends = parseDepends(fields["Depends"]) + parseDepends(fields["Pre-Depends"]),
                filename = filename,
                sha256 = fields["SHA256"],
                size = fields["Size"]?.toLongOrNull() ?: -1,
            )
        }
        return result
    }

    /** "a, b (>= 1.0), c | d" → [a, b, c]（候補が複数あるときは先頭を使う） */
    private fun parseDepends(value: String?): List<String> {
        if (value.isNullOrBlank()) return emptyList()
        return value.split(',').mapNotNull { part ->
            part.split('|').first().trim().substringBefore(' ').substringBefore('(').trim()
                .takeIf { it.isNotEmpty() }
        }
    }

    /** root パッケージと、その依存を全部たどって一覧にする */
    fun resolve(index: Map<String, Pkg>, root: String): List<Pkg> {
        val out = LinkedHashMap<String, Pkg>()
        val stack = ArrayDeque<String>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val name = stack.removeLast()
            if (name in out) continue
            val pkg = index[name]
            if (pkg == null) {
                log("  ※ $name は一覧に無いのでスキップ")
                continue
            }
            out[name] = pkg
            pkg.depends.forEach { if (it !in out) stack.add(it) }
        }
        return out.values.toList()
    }

    /**
     * .deb を dest にダウンロードして、一覧に書いてある大きさと SHA256 が一致するか確かめる。
     * 途中で失敗したときや一致しないときは、書きかけのファイルを消す。
     */
    fun download(pkg: Pkg, dest: File) {
        // 一覧の Filename は置き場からの相対パスのはず。別の場所を指すものは使わない
        val fn = pkg.filename
        if (fn.startsWith("/") || fn.contains("..") || fn.contains("://") || !Regex("^[A-Za-z0-9._+~/%-]+$").matches(fn)) {
            throw IllegalStateException("${pkg.name} のファイル名がおかしいので、ダウンロードしません")
        }
        if (pkg.sha256 == null) log("  ※ ${pkg.name} は一覧にチェックサムが無いので、確かめずに使います")
        val url = "$base/$fn"
        val md = MessageDigest.getInstance("SHA-256")
        var done = 0L
        try {
            val conn = open(url)
            try {
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: pkg.size
                var lastReport = 0L
                BufferedInputStream(conn.inputStream).use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                            done += n
                            if (total > 5_000_000 && done - lastReport > 5_000_000) {
                                lastReport = done
                                log("    ${done / 1_000_000}MB / ${total / 1_000_000}MB")
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            if (pkg.size > 0 && done != pkg.size) {
                throw IllegalStateException("${pkg.name} の大きさが一覧と違います（${done} / ${pkg.size} バイト）")
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (pkg.sha256 != null && !pkg.sha256.equals(actual, ignoreCase = true)) {
                throw IllegalStateException("${pkg.name} のチェックサムが一致しません")
            }
        } catch (e: Throwable) {
            dest.delete()
            throw e
        }
    }

    private fun httpGet(url: String): ByteArray {
        val conn = open(url)
        try {
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect()
            throw IllegalStateException("HTTP $code: $url")
        }
        return conn
    }
}
