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

    private fun read(f: File): Mod {
        val enabled = f.name.endsWith(".jar")
        var name = f.name.removeSuffix(".disabled").removeSuffix(".jar")
        val ids = mutableSetOf<String>()
        val req = mutableSetOf<String>()
        try {
            ZipFile(f).use { z ->
                fun text(path: String) = z.getEntry(path)?.let { e -> z.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }
                (text("META-INF/neoforge.mods.toml") ?: text("META-INF/mods.toml"))?.let { t ->
                    val (n, i, r) = parseToml(t); n?.let { name = it }; ids += i; req += r
                }
                text("fabric.mod.json")?.let { t ->
                    val o = JSONObject(t)
                    o.optString("name").ifEmpty { null }?.let { name = it }
                    o.optString("id").ifEmpty { null }?.let { ids += it }
                    o.optJSONArray("provides")?.let { a -> for (k in 0 until a.length()) ids += a.optString(k) }
                    o.optJSONObject("depends")?.keys()?.forEach { req += it }
                }
                text("quilt.mod.json")?.let { t ->
                    val ql = JSONObject(t).optJSONObject("quilt_loader")
                    if (ql != null) {
                        ql.optString("id").ifEmpty { null }?.let { ids += it }
                        ql.optJSONObject("metadata")?.optString("name")?.ifEmpty { null }?.let { name = it }
                        ql.optJSONArray("depends")?.let { a -> req += depIds(a) }
                    }
                }
                (text("paper-plugin.yml") ?: text("plugin.yml"))?.let { t ->
                    Regex("(?m)^name:\\s*['\"]?([^'\"\\n]+)").find(t)?.let { name = it.groupValues[1].trim(); ids += name.lowercase() }
                    Regex("(?m)^depend:\\s*\\[([^\\]]*)\\]").find(t)?.let { m ->
                        m.groupValues[1].split(',').map { it.trim().trim('\'', '"').lowercase() }.filter { it.isNotEmpty() }.forEach { req += it }
                    }
                }
            }
        } catch (e: Exception) {
            // 読めない jar は名前だけで出す
        }
        return Mod(f, enabled, name, ids, req.filter { it !in builtIn && it !in ids }.toSet())
    }

    private fun depIds(a: JSONArray): List<String> = (0 until a.length()).mapNotNull { i ->
        when (val v = a.get(i)) {
            is String -> v
            is JSONObject -> if (v.optBoolean("optional", false)) null else v.optString("id").ifEmpty { null }
            else -> null
        }
    }

    /** mods.toml をざっくり読む: 表示名、modId、必須の依存 */
    private fun parseToml(t: String): Triple<String?, Set<String>, Set<String>> {
        var name: String? = null
        val ids = mutableSetOf<String>()
        val req = mutableSetOf<String>()
        var section = ""
        var depId: String? = null
        var depRequired = false
        fun flushDep() {
            if (depId != null && depRequired) req += depId!!
            depId = null; depRequired = false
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
                if (k == "modId") depId = v
                if (k == "mandatory" && v == "true") depRequired = true
                if (k == "type" && v.lowercase() == "required") depRequired = true
            }
        }
        if (section.startsWith("[[dependencies")) flushDep()
        return Triple(name, ids, req)
    }

    /** 足りない前提MOD: 「L2 Hostility に必要な l2library がオフです」など */
    fun problems(mods: List<Mod>): List<String> {
        val on = mods.filter { it.enabled }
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
        }.distinct()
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
    fun add(ctx: Context, p: Profile, uri: Uri): String? {
        val dir = Profiles.addonDir(ctx, p) ?: return "このワールドには入れられません"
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
        if (!name.endsWith(".jar") || name.length <= 4) return "「$name」は jar ファイルではないので入れませんでした"
        val dest = File(dir, name)
        if (File(dir, "$name.disabled").exists()) return "「$name」はオフの状態で入っています。一覧でオンにしてください"
        val tmp = File(dir, ".$name.part")
        try {
            val ok = ctx.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it) }
                true
            } ?: false
            if (!ok) return "「$name」を読めませんでした"
            // jar（＝zip）として開けるか確かめる
            try { ZipFile(tmp).use { } } catch (e: Exception) { return "「$name」は壊れているか、jar ファイルではありません" }
            if (dest.exists() && !dest.delete()) return "「$name」を置き換えられませんでした"
            if (!tmp.renameTo(dest)) return "「$name」を保存できませんでした"
            return null
        } catch (e: Exception) {
            return "「$name」をコピーできませんでした（${e.message}）"
        } finally {
            tmp.delete()
        }
    }
}
