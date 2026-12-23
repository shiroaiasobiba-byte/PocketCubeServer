package jp.shiroai.pocketcube

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

/**
 * MOD（Paper ならプラグイン）の一覧。jar の中の説明ファイルから名前と前提MODを読む。
 * オフにするときは「.jar.disabled」に名前を変える（ローダーは .jar だけを読む）。
 */
object Mods {

    data class Mod(
        val file: File,
        val enabled: Boolean,
        val name: String,
        val ids: Set<String>,
        val requires: Set<String>,
        /** どのローダー用か: forge / neoforge / fabric / quilt / plugin */
        val kinds: Set<String> = emptySet(),
        /** 遊ぶ側（画面）だけで使う MOD */
        val clientOnly: Boolean = false,
        /** 対応する Minecraft のバージョンの書き方（Fabric/Quilt の条件、または Forge の範囲） */
        val mcReq: List<String> = emptyList(),
        val mcReqIsRange: Boolean = false,
    )

    /** ローダー本体や Minecraft など、MOD として入れなくてよいもの */
    private val builtIn = setOf(
        "minecraft", "java", "forge", "neoforge", "javafml", "lowcodefml", "fml", "mcp",
        "fabricloader", "fabric-loader", "quilt_loader", "quilt_base", "paper", "spigot", "bukkit",
    )

    fun list(ctx: Context, p: Profile): List<Mod> {
        val dir = Profiles.addonDir(ctx, p) ?: return emptyList()
        return dir.listFiles()?.filter { it.isFile && (it.name.endsWith(".jar") || it.name.endsWith(".jar.disabled")) }
            ?.map { read(it) }?.sortedBy { it.name.lowercase() } ?: emptyList()
    }

    /** 1つの jar を読む（追加した直後の確認用） */
    fun inspect(f: File): Mod = read(f)

    private fun read(f: File): Mod {
        val enabled = f.name.endsWith(".jar")
        var name = f.name.removeSuffix(".disabled").removeSuffix(".jar")
        val ids = mutableSetOf<String>()
        val req = mutableSetOf<String>()
        val kinds = mutableSetOf<String>()
        var clientOnly = false
        val mcReq = mutableListOf<String>()
        var isRange = false
        try {
            ZipFile(f).use { z ->
                fun text(path: String) = z.getEntry(path)?.let { e -> z.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }
                if (z.getEntry("META-INF/neoforge.mods.toml") != null) kinds += "neoforge"
                if (z.getEntry("META-INF/mods.toml") != null) kinds += "forge"
                (text("META-INF/neoforge.mods.toml") ?: text("META-INF/mods.toml"))?.let { t ->
                    val tm = parseToml(t); tm.name?.let { name = it }; ids += tm.ids; req += tm.req
                    tm.mcRange?.let { mcReq += it; isRange = true }
                }
                text("fabric.mod.json")?.let { t ->
                    kinds += "fabric"
                    val o = JSONObject(t)
                    if (o.optString("environment") == "client") clientOnly = true
                    o.optJSONObject("depends")?.opt("minecraft")?.let { v ->
                        when (v) {
                            is String -> mcReq += v
                            is JSONArray -> for (k in 0 until v.length()) mcReq += v.optString(k)
                        }
                    }
                    o.optString("name").ifEmpty { null }?.let { name = it }
                    o.optString("id").ifEmpty { null }?.let { ids += it }
                    o.optJSONArray("provides")?.let { a -> for (k in 0 until a.length()) ids += a.optString(k) }
                    o.optJSONObject("depends")?.keys()?.forEach { req += it }
                }
                text("quilt.mod.json")?.let { t ->
                    kinds += "quilt"
                    val ql = JSONObject(t).optJSONObject("quilt_loader")
                    if (ql != null) {
                        ql.optString("id").ifEmpty { null }?.let { ids += it }
                        ql.optJSONObject("metadata")?.optString("name")?.ifEmpty { null }?.let { name = it }
                        ql.optJSONArray("depends")?.let { a -> req += depIds(a) }
                    }
                }
                (text("paper-plugin.yml") ?: text("plugin.yml"))?.let { t ->
                    kinds += "plugin"
                    Regex("(?m)^name:\\s*['\"]?([^'\"\\n]+)").find(t)?.let { name = it.groupValues[1].trim(); ids += name.lowercase() }
                    Regex("(?m)^depend:\\s*\\[([^\\]]*)\\]").find(t)?.let { m ->
                        m.groupValues[1].split(',').map { it.trim().trim('\'', '"').lowercase() }.filter { it.isNotEmpty() }.forEach { req += it }
                    }
                }
            }
        } catch (e: Exception) {
            // 読めない jar は名前だけで出す
        }
        return Mod(f, enabled, name, ids, req.filter { it !in builtIn && it !in ids }.toSet(), kinds, clientOnly, mcReq, isRange)
    }

    private fun depIds(a: JSONArray): List<String> = (0 until a.length()).mapNotNull { i ->
        when (val v = a.get(i)) {
            is String -> v
            is JSONObject -> if (v.optBoolean("optional", false)) null else v.optString("id").ifEmpty { null }
            else -> null
        }
    }

    /** mods.toml をざっくり読む: 表示名、modId、必須の依存 */
    private class Toml(val name: String?, val ids: Set<String>, val req: Set<String>, val mcRange: String?)

    private fun parseToml(t: String): Toml {
        var name: String? = null
        val ids = mutableSetOf<String>()
        val req = mutableSetOf<String>()
        var section = ""
        var depId: String? = null
        var depRequired = false
        var depRange: String? = null
        var mcRange: String? = null
        fun flushDep() {
            if (depId != null && depRequired) req += depId!!
            if (depId == "minecraft" && depRange != null) mcRange = depRange
            depId = null; depRequired = false; depRange = null
        }
        for (raw in t.lines()) {
            val line = raw.substringBefore(" #").trim()
            if (line.startsWith("[")) {
                if (section.startsWith("[[dependencies")) flushDep()
                section = line
                continue
            }
            val k = line.substringBefore('=').trim()
            val v = line.substringAfter('=', "").trim().trim('"', '\'')
            if (section == "[[mods]]") {
                if (k == "modId") ids += v
                if (k == "displayName" && name == null) name = v
            } else if (section.startsWith("[[dependencies")) {
                if (k == "modId") { if (depId != null) flushDep(); depId = v }
                if (k == "versionRange") depRange = v
                if (k == "mandatory" && v == "true") depRequired = true
                if (k == "type" && v.lowercase() == "required") depRequired = true
            }
        }
        if (section.startsWith("[[dependencies")) flushDep()
        return Toml(name, ids, req, mcRange)
    }

    /** 足りない前提MOD: 「L2 Hostility に必要な l2library がオフです」など */
    fun problems(mods: List<Mod>, p: Profile? = null): List<String> {
        val on = mods.filter { it.enabled }
        val fit = if (p == null) emptyList() else on.mapNotNull { fitProblem(it, p) }
        val haveOn = on.flatMap { it.ids }.toSet()
        val off = mods.filter { !it.enabled }
        return on.flatMap { m ->
            m.requires.filter { it !in haveOn }.filter { dep ->
                // Fabric API の中の細かいモジュール（fabric-xxx-v1 など）は Fabric API 本体に入っている
                !(dep.startsWith("fabric") && ("fabric-api" in haveOn || "quilted_fabric_api" in haveOn)) &&
                    !(dep.startsWith("quilt") && "quilted_fabric_api" in haveOn)
            }.map { dep ->
                val offMod = off.firstOrNull { dep in it.ids }
                if (offMod != null) "${m.name} に必要な ${offMod.name} がオフです。オンにしないと起動に失敗することがあります。"
                else "${m.name} に必要な「$dep」が入っていません。"
            }
        }.let { fit + it }.distinct()
    }

    /** このワールドに合わない MOD か（ローダー違い・Minecraft のバージョン違い・画面だけの MOD） */
    fun fitProblem(m: Mod, p: Profile): String? {
        val k = m.kinds
        if (k.isNotEmpty()) {
            val ok = when (p.type) {
                ServerType.FABRIC -> "fabric" in k
                ServerType.QUILT -> "quilt" in k || "fabric" in k
                ServerType.FORGE -> "forge" in k
                ServerType.NEOFORGE -> "neoforge" in k || "forge" in k
                ServerType.PAPER -> "plugin" in k
                // Nukkit 系も plugin.yml を使うので、Paper 用と見分けられない。中身までは確かめない
                ServerType.PNX -> "plugin" in k
                ServerType.VANILLA -> true
            }
            if (!ok) {
                val forWhat = when {
                    "plugin" in k -> "Paper などのプラグイン"
                    "neoforge" in k -> "NeoForge 用"
                    "forge" in k -> "Forge 用"
                    "quilt" in k -> "Quilt 用"
                    else -> "Fabric 用"
                }
                return "${m.name} は${forWhat}です。このワールド（${p.type.label}）では使えません。"
            }
        }
        if (m.clientOnly) return "${m.name} は遊ぶ側（PC）だけで使う MOD です。サーバーでは読み込まれません。"
        if (m.mcReq.isNotEmpty() && !VersionCheck.matches(p.mc, m.mcReq, m.mcReqIsRange)) {
            return "${m.name} は Minecraft ${m.mcReq.joinToString(" / ")} 用です。このワールドは ${p.mc} なので、このままだと起動しません。"
        }
        return null
    }

    /** ほかの MOD から必要とされているか（「前提MOD」の札） */
    fun isLibrary(m: Mod, mods: List<Mod>): Boolean = mods.any { o -> o !== m && o.requires.any { it in m.ids } }

    fun setEnabled(m: Mod, on: Boolean): Boolean {
        val target = if (on) File(m.file.parentFile, m.file.name.removeSuffix(".disabled"))
        else File(m.file.parentFile, m.file.name + ".disabled")
        // 同じ名前のファイルがもう一方にあると上書きして消してしまうので、やめておく
        if (target.exists()) return false
        return m.file.renameTo(target)
    }

    /**
     * 選んだファイルを mods（plugins）フォルダにコピーする。
     * うまくいったら null、だめなら画面に出す理由を返す。
     * 途中で失敗した書きかけの jar がローダーに読まれないよう、別名で書いてから名前を変える。
     */
    fun add(ctx: Context, p: Profile, uri: Uri): String? = addFile(ctx, p, uri).first

    /** add と同じ。うまくいったときは入れたファイルも返す（合うかどうかの確認に使う） */
    fun addFile(ctx: Context, p: Profile, uri: Uri): Pair<String?, File?> {
        val dir = Profiles.addonDir(ctx, p) ?: return ("このワールドには入れられません" to null)
        var name = "mod-${System.currentTimeMillis()}.jar"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { name = it }
            }
        } catch (_: Exception) {
        }
        // フォルダの区切りや制御文字は使わない
        name = name.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_").replace("..", "_").trim().trimStart('.')
        if (name.lowercase().endsWith(".jar") && !name.endsWith(".jar")) name = name.dropLast(4) + ".jar"
        if (!name.endsWith(".jar") || name.length <= 4) return ("「$name」は jar ファイルではないので入れませんでした" to null)
        val dest = File(dir, name)
        if (File(dir, "$name.disabled").exists()) return ("「$name」はオフの状態で入っています。一覧でオンにしてください" to null)
        val tmp = File(dir, ".$name.part")
        try {
            val ok = ctx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it) }
                true
            } ?: false
            if (!ok) return ("「$name」を読めませんでした" to null)
            // jar（＝zip）として開けるか確かめる
            try { ZipFile(tmp).use { } } catch (e: Exception) { return ("「$name」は壊れているか、jar ファイルではありません" to null) }
            if (dest.exists() && !dest.delete()) return ("「$name」を置き換えられませんでした" to null)
            if (!tmp.renameTo(dest)) return ("「$name」を保存できませんでした" to null)
            return (null to dest)
        } catch (e: Exception) {
            return ("「$name」をコピーできませんでした（${e.message}）" to null)
        } finally {
            tmp.delete()
        }
    }
}

/**
 * MOD が書いている「対応する Minecraft のバージョン」と、ワールドのバージョンを比べる。
 * Fabric/Quilt: 「1.20.1」「>=1.20」「~1.20.1」「1.20.x」「*」など（配列はどれか1つ合えばよい）
 * Forge/NeoForge: 「[1.20.1,1.21)」のような範囲
 * 読めない書き方のときは「合う」として扱う（間違って止めないように）
 */
object VersionCheck {

    fun matches(mc: String, reqs: List<String>, isRange: Boolean): Boolean = try {
        if (isRange) reqs.all { rangeOk(mc, it) } else reqs.any { predOk(mc, it) }
    } catch (e: Exception) { true }

    /** 1.20.1 と 1.21、26.4 と 26.4-snapshot-4 などを比べる。後ろに付いた -xxx は正式版より前 */
    fun compare(a: String, b: String): Int {
        val (ca, pa) = split(a); val (cb, pb) = split(b)
        val na = ca.split('.').map { it.toIntOrNull() ?: 0 }
        val nb = cb.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(na.size, nb.size)) {
            val c = na.getOrElse(i) { 0 }.compareTo(nb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return when {
            pa == null && pb == null -> 0
            pa == null -> 1
            pb == null -> -1
            else -> pa.compareTo(pb)
        }
    }

    private fun split(v: String): Pair<String, String?> {
        val s = v.trim().substringBefore('+')
        val i = s.indexOf('-')
        return if (i < 0) s to null else s.substring(0, i) to s.substring(i + 1)
    }

    private fun predOk(mc: String, pred: String): Boolean {
        val terms = pred.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return true
        return terms.all { termOk(mc, it) }
    }

    private fun termOk(mc: String, t: String): Boolean {
        if (t == "*") return true
        val ops = listOf(">=", "<=", ">", "<", "=", "~", "^")
        val op = ops.firstOrNull { t.startsWith(it) } ?: ""
        val v = t.removePrefix(op)
        if (v.contains('x') || v.contains('X') || v.contains('*')) {
            // 1.20.x: x より前が同じならよい
            val head = v.split('.').takeWhile { it != "x" && it != "X" && it != "*" }
            val parts = split(mc).first.split('.')
            return head.withIndex().all { (i, h) -> parts.getOrNull(i) == h }
        }
        val c = compare(mc, v)
        return when (op) {
            ">=" -> c >= 0
            "<=" -> c <= 0
            ">" -> c > 0
            "<" -> c < 0
            "~" -> c >= 0 && sameUpTo(mc, v, 2)
            "^" -> c >= 0 && sameUpTo(mc, v, 1)
            else -> c == 0
        }
    }

    private fun sameUpTo(a: String, b: String, n: Int): Boolean {
        val pa = split(a).first.split('.'); val pb = split(b).first.split('.')
        return (0 until n).all { (pa.getOrNull(it) ?: "0") == (pb.getOrNull(it) ?: "0") }
    }

    /** Maven の範囲。「1.20.1」だけ（おすすめの意味）や「*」は何でもよい */
    private fun rangeOk(mc: String, r: String): Boolean {
        val s = r.trim()
        if (s.isEmpty() || s == "*" || !(s.startsWith("[") || s.startsWith("("))) return true
        val parts = Regex("[\\[(][^\\])]*[\\])]").findAll(s).map { it.value }.toList()
        if (parts.isEmpty()) return true
        return parts.any { one ->
            val inner = one.substring(1, one.length - 1)
            val lowIn = one.startsWith("["); val highIn = one.endsWith("]")
            if (!inner.contains(',')) return@any compare(mc, inner.trim()) == 0
            val lo = inner.substringBefore(',').trim(); val hi = inner.substringAfter(',').trim()
            val loOk = lo.isEmpty() || compare(mc, lo).let { if (lowIn) it >= 0 else it > 0 }
            val hiOk = hi.isEmpty() || compare(mc, hi).let { if (highIn) it <= 0 else it < 0 }
            loOk && hiOk
        }
    }
}
