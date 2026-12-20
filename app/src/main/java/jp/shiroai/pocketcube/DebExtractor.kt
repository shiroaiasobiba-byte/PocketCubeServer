package jp.shiroai.pocketcube

import android.system.Os
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.tukaani.xz.XZInputStream

/**
 * Termux の .deb を展開する。
 *
 * .deb は「ar アーカイブ」で、その中の data.tar.xz に本体が入っている。
 * 中身は ./data/data/com.termux/files/usr/... というパスなので、
 * その部分をこのアプリの usr フォルダに置き換えて書き出す。
 */
class DebExtractor(private val usrDir: File, private val log: (String) -> Unit) {

    companion object {
        /** 長い名前や pax の見出しの上限（これより大きいのは壊れたファイルとみなす） */
        private const val MAX_META = 1L shl 20
    }

    private val termuxPrefix = "data/data/com.termux/files/usr/"
    private val termuxPrefixAbs = "/data/data/com.termux/files/usr"
    /** usr フォルダの本当の場所（シンボリックリンクをたどったあと） */
    private val usrCanon: String by lazy { usrDir.apply { mkdirs() }.canonicalPath }

    /**
     * f が usr フォルダの中にあるか。途中のフォルダがシンボリックリンクで外を指していると
     * 外に書いてしまうので、たどったあとの場所で確かめる。
     */
    private fun inside(f: File): Boolean {
        val c = try { f.canonicalPath } catch (e: IOException) { return false }
        return c == usrCanon || c.startsWith(usrCanon + File.separator)
    }

    /** 書き出す前に、親フォルダが usr の中にあるか確かめる */
    private fun safeParent(target: File): Boolean = target.parentFile?.let { inside(it) } ?: false

    fun extract(deb: File) {
        BufferedInputStream(deb.inputStream(), 64 * 1024).use { input ->
            val magic = readExact(input, 8)
            if (String(magic, Charsets.US_ASCII) != "!<arch>\n") throw IOException("deb ではありません: ${deb.name}")
            while (true) {
                val header = readFully(input, 60) ?: break
                val name = String(header, 0, 16, Charsets.US_ASCII).trim().trimEnd('/')
                val size = String(header, 48, 10, Charsets.US_ASCII).trim().toLong()
                if (name.startsWith("data.tar")) {
                    val limited = LimitedInputStream(input, size)
                    val decompressed: InputStream = when {
                        name.endsWith(".xz") -> XZInputStream(limited)
                        name.endsWith(".gz") -> GZIPInputStream(limited)
                        name == "data.tar" -> limited
                        else -> throw IOException("対応していない圧縮形式: $name")
                    }
                    extractTar(BufferedInputStream(decompressed, 64 * 1024))
                    return
                }
                skip(input, size + (size % 2)) // ar の各ファイルは 2 バイト境界にそろえてある
            }
            throw IOException("data.tar が見つかりません: ${deb.name}")
        }
    }

    private fun extractTar(input: InputStream) {
        var longName: String? = null
        var longLink: String? = null
        var paxPath: String? = null
        var paxLink: String? = null
        while (true) {
            val header = readFully(input, 512) ?: return
            if (header.all { it.toInt() == 0 }) return // アーカイブの終わり

            val type = header[156].toInt().toChar()
            val size = parseOctal(header, 124, 12)
            val mode = parseOctal(header, 100, 8).toInt()
            var name = cString(header, 0, 100)
            val prefix = cString(header, 345, 155)
            if (prefix.isNotEmpty()) name = "$prefix/$name"
            var link = cString(header, 157, 100)
            val padded = (size + 511) / 512 * 512

            when (type) {
                'L', 'K', 'x' -> if (size > MAX_META) throw IOException("tar の見出しが大きすぎます")
            }
            when (type) {
                'L' -> { longName = String(readExact(input, size.toInt()), Charsets.UTF_8).trimEnd('\u0000'); skip(input, padded - size); continue }
                'K' -> { longLink = String(readExact(input, size.toInt()), Charsets.UTF_8).trimEnd('\u0000'); skip(input, padded - size); continue }
                'x' -> {
                    val pax = parsePax(readExact(input, size.toInt()))
                    paxPath = pax["path"]; paxLink = pax["linkpath"]
                    skip(input, padded - size); continue
                }
                'g' -> { skip(input, padded); continue }
            }

            name = paxPath ?: longName ?: name
            link = paxLink ?: longLink ?: link
            longName = null; longLink = null; paxPath = null; paxLink = null

            val target = mapPath(name)
            if (target == null) {
                skip(input, padded)
                continue
            }

            if (!safeParent(target)) {
                log("  ※ usr の外を指すので飛ばします: $name")
                skip(input, padded)
                continue
            }

            when (type) {
                '5' -> if (!target.exists() || inside(target)) target.mkdirs()
                '2' -> {
                    target.parentFile?.mkdirs()
                    target.delete()
                    val linkTarget = if (link.startsWith(termuxPrefixAbs)) usrDir.path + link.removePrefix(termuxPrefixAbs) else link
                    try {
                        Os.symlink(linkTarget, target.path)
                    } catch (e: Exception) {
                        log("  ※ シンボリックリンクを作れません: $name -> $link (${e.message})")
                    }
                }
                '1' -> {
                    val src = mapPath(link)
                    if (src != null && src.exists() && inside(src)) {
                        target.parentFile?.mkdirs()
                        src.copyTo(target, overwrite = true)
                        if (src.canExecute()) target.setExecutable(true, true)
                    }
                }
                '0', '\u0000', '7' -> {
                    target.parentFile?.mkdirs()
                    target.delete()
                    target.outputStream().use { out -> copyN(input, out, size) }
                    skip(input, padded - size)
                    if (mode and 0b001_001_001 != 0) target.setExecutable(true, true)
                    continue
                }
                else -> { /* その他（デバイスファイルなど）は不要 */ }
            }
            skip(input, padded)
        }
    }

    /** Termux のパスをアプリの usr フォルダ内のパスに変える。usr の外のものは捨てる */
    private fun mapPath(raw: String): File? {
        var p = raw.removePrefix("./").removePrefix("/")
        if (!p.startsWith(termuxPrefix)) return null
        p = p.removePrefix(termuxPrefix).trimEnd('/')
        if (p.isEmpty()) return null
        if (p.split('/').any { it == ".." }) return null
        return File(usrDir, p)
    }

    private fun parsePax(bytes: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        while (i < bytes.size) {
            val sp = (i until bytes.size).firstOrNull { bytes[it] == ' '.code.toByte() } ?: break
            val len = String(bytes, i, sp - i, Charsets.US_ASCII).toIntOrNull() ?: break
            if (len <= sp - i + 1 || i + len > bytes.size) break
            val record = String(bytes, sp + 1, len - (sp - i) - 2, Charsets.UTF_8)
            val eq = record.indexOf('=')
            if (eq > 0) out[record.substring(0, eq)] = record.substring(eq + 1)
            i += len
        }
        return out
    }

    private fun cString(b: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && b[end].toInt() != 0) end++
        return String(b, off, end - off, Charsets.UTF_8)
    }

    private fun parseOctal(b: ByteArray, off: Int, len: Int): Long {
        // 大きなファイルは base-256 形式のことがある
        if (b[off].toInt() and 0x80 != 0) {
            var v = 0L
            for (i in off + 1 until off + len) v = (v shl 8) or (b[i].toLong() and 0xff)
            return v
        }
        val s = cString(b, off, len).trim()
        return if (s.isEmpty()) 0 else s.toLong(8)
    }

    private fun readFully(input: InputStream, n: Int): ByteArray? {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(buf, read, n - read)
            if (r < 0) return if (read == 0) null else throw IOException("途中でファイルが終わりました")
            read += r
        }
        return buf
    }

    private fun readExact(input: InputStream, n: Int): ByteArray =
        readFully(input, n) ?: throw IOException("途中でファイルが終わりました")

    private fun skip(input: InputStream, n: Long) {
        var left = n
        val buf = ByteArray(8192)
        while (left > 0) {
            val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw IOException("途中でファイルが終わりました")
            left -= r
        }
    }

    private fun copyN(input: InputStream, out: java.io.OutputStream, n: Long) {
        var left = n
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw IOException("途中でファイルが終わりました")
            out.write(buf, 0, r)
            left -= r
        }
    }

    /** 元のストリームから決まったバイト数だけ読む */
    private class LimitedInputStream(private val inner: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val r = inner.read()
            if (r >= 0) left--
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val r = inner.read(b, off, minOf(len.toLong(), left).toInt())
            if (r > 0) left -= r
            return r
        }

        override fun close() { /* 元のストリームは閉じない */ }
    }
}
