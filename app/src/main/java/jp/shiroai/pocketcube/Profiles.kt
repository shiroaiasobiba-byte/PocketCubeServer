package jp.shiroai.pocketcube

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * サーバー構成（＝ワールド1つぶん）。種類・バージョン・MOD・ワールドを構成ごとに別々に持つ。
 * 置き場所: Android/data/jp.shiroai.pocketcube/files/profiles/<id>/
 *   pocketcube.json … この構成の情報
 *   server/         … サーバー本体・ワールド・mods
 *   backups/        … ワールドのバックアップ
 */
data class Profile(
    val id: String,
    var name: String,
    val type: ServerType,
    val mc: String,
    val loader: String?,
    /** 入れたあとに、サーバー本体が新しい Java を要ると分かったら上げる */
    var java: Int,
    val created: Long,
    var lastPlayed: Long = 0,
    var installed: Boolean = false,
    /** java の後ろに付ける起動の引数（インストール後に決まる） */
    var launch: List<String> = emptyList(),
) {
    val description: String
        get() = when (type) {
            ServerType.VANILLA -> "バニラ ・ Minecraft $mc"
            ServerType.PAPER -> "Paper ビルド $loader ・ Minecraft $mc"
            ServerType.PNX -> "PowerNukkitX $loader ・ 統合版 ${Catalog.bedrockLabel(mc)}"
            else -> "${type.label} $loader ・ Minecraft $mc"
        }
    val shortDesc: String get() = if (type.isBedrock) "統合版 ${Catalog.bedrockLabel(mc)}" else "${type.label} $mc"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type.id).put("mc", mc)
        .put("loader", loader ?: JSONObject.NULL).put("java", java).put("created", created)
        .put("lastPlayed", lastPlayed).put("installed", installed)
        .put("launch", JSONArray(launch))

    companion object {
        fun fromJson(o: JSONObject): Profile {
            val l = o.optJSONArray("launch")
            return Profile(
                id = o.getString("id"),
                name = o.optString("name", "ワールド"),
                type = ServerType.of(o.optString("type")),
                mc = o.getString("mc"),
                loader = if (o.isNull("loader")) null else o.optString("loader"),
                java = o.optInt("java", 17),
                created = o.optLong("created"),
                lastPlayed = o.optLong("lastPlayed"),
                installed = o.optBoolean("installed"),
                launch = if (l == null) emptyList() else (0 until l.length()).map { l.getString(it) },
            )
        }
    }
}

object Profiles {

    fun root(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "profiles").apply { mkdirs() }
    fun dir(ctx: Context, p: Profile) = File(root(ctx), p.id)
    fun serverDir(ctx: Context, p: Profile) = File(dir(ctx, p), "server").apply { mkdirs() }
    fun backupDir(ctx: Context, p: Profile) = File(dir(ctx, p), "backups").apply { mkdirs() }
    fun addonDir(ctx: Context, p: Profile): File? = p.type.addonDir?.let { File(serverDir(ctx, p), it).apply { mkdirs() } }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Profile> {
        migrateOldServer(ctx)
        return root(ctx).listFiles()?.mapNotNull { d ->
            val f = File(d, "pocketcube.json")
            if (!f.isFile) null else try { Profile.fromJson(JSONObject(f.readText())) } catch (e: Exception) { null }
        }?.sortedByDescending { maxOf(it.lastPlayed, it.created) } ?: emptyList()
    }

    fun get(ctx: Context, id: String?): Profile? = id?.let { all(ctx).firstOrNull { p -> p.id == it } }

    fun current(ctx: Context): Profile? = get(ctx, prefs(ctx).getString("current", null)) ?: all(ctx).firstOrNull()

    fun setCurrent(ctx: Context, p: Profile) = prefs(ctx).edit().putString("current", p.id).apply()

    fun save(ctx: Context, p: Profile) {
        val d = dir(ctx, p).apply { mkdirs() }
        File(d, "pocketcube.json").writeText(p.toJson().toString(2))
    }

    fun create(ctx: Context, name: String, type: ServerType, mc: String, loader: String?): Profile {
        // 同じ ID のフォルダがあれば作り直す（同じミリ秒に2回作ったときなど）
        var t = System.currentTimeMillis()
        while (File(root(ctx), "p" + t.toString(36)).exists()) t++
        val id = "p" + t.toString(36)
        val p = Profile(id, name, type, mc, loader, Catalog.javaFor(type, mc), System.currentTimeMillis())
        save(ctx, p)
        serverDir(ctx, p)
        return p
    }

    fun delete(ctx: Context, p: Profile) {
        dir(ctx, p).deleteRecursively()
        if (prefs(ctx).getString("current", null) == p.id) prefs(ctx).edit().remove("current").apply()
    }

    fun touch(ctx: Context, p: Profile) {
        p.lastPlayed = System.currentTimeMillis()
        save(ctx, p)
    }

    fun sizeOf(f: File): Long = if (f.isDirectory) (f.listFiles()?.sumOf { sizeOf(it) } ?: 0L) else f.length()

    fun addonCount(ctx: Context, p: Profile): Int =
        p.type.addonDir?.let { File(serverDir(ctx, p), it).listFiles()?.count { f -> f.name.endsWith(".jar") } } ?: 0

    /**
     * 試作その3〜5で作ったサーバー（files/server）があれば、
     * 最初の構成「world」（Forge 1.20.1）としてそのまま引き継ぐ。ワールドも MOD もそのまま。
     */
    @Synchronized
    private fun migrateOldServer(ctx: Context) {
        val old = File(ctx.getExternalFilesDir(null) ?: return, "server")
        if (!old.isDirectory) return
        val forgeDir = File(old, "libraries/net/minecraftforge/forge").listFiles()
            ?.filter { File(it, "unix_args.txt").exists() }?.maxByOrNull { it.name }
        val full = forgeDir?.name ?: "1.20.1-47.4.28"
        val mc = full.substringBefore('-')
        val forge = full.substringAfter('-')
        val id = "p" + System.currentTimeMillis().toString(36)
        val p = Profile(id, "world", ServerType.FORGE, mc, forge, 17, System.currentTimeMillis(), System.currentTimeMillis())
        val pd = dir(ctx, p).apply { mkdirs() }
        val dest = File(pd, "server")
        if (!old.renameTo(dest)) {
            // 移せなかったときは空のフォルダを残さない（毎回ふえてしまうため）
            pd.deleteRecursively()
            return
        }
        p.installed = forgeDir != null
        p.launch = Installer.launchArgsFromRunSh(dest, p)
        save(ctx, p)
        setCurrent(ctx, p)
        ServerManager.log("以前のサーバー（Forge $full）を構成「world」として引き継ぎました")
    }
}

/** アプリ全体の設定 */
object Settings {
    private fun p(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** この端末で選べるメモリ上限（MB）。全体から 3GB ほどは Android とほかのアプリに残す */
    fun maxMemoryMb(ctx: Context): Int {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        val total = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
        val totalMb = (total / 1024 / 1024).toInt()
        return maxOf(2048, ((totalMb - 3072) / 512) * 512)
    }
    /** 保存した値を端末の上限までに収めて返す（初期値 4GB が多すぎる端末のため） */
    fun memoryMb(ctx: Context) = p(ctx).getInt("memoryMb", 4096).coerceIn(1024, maxMemoryMb(ctx))
    fun setMemoryMb(ctx: Context, v: Int) = p(ctx).edit().putInt("memoryMb", v).apply()
    fun autoBackup(ctx: Context) = p(ctx).getBoolean("autoBackup", true)
    fun setAutoBackup(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("autoBackup", v).apply()
    fun keepBackups(ctx: Context) = p(ctx).getInt("keepBackups", 5)
    fun setKeepBackups(ctx: Context, v: Int) = p(ctx).edit().putInt("keepBackups", v).apply()
    fun tempWarn(ctx: Context) = p(ctx).getInt("tempWarn", 45)
    fun setTempWarn(ctx: Context, v: Int) = p(ctx).edit().putInt("tempWarn", v).apply()
    fun battWarn(ctx: Context) = p(ctx).getInt("battWarn", 20)
    fun setBattWarn(ctx: Context, v: Int) = p(ctx).edit().putInt("battWarn", v).apply()
    fun chargingOnly(ctx: Context) = p(ctx).getBoolean("chargingOnly", false)
    fun setChargingOnly(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("chargingOnly", v).apply()
    fun lastBackupDay(ctx: Context, id: String) = p(ctx).getString("lastBackup_$id", "") ?: ""
    fun setLastBackupDay(ctx: Context, id: String, v: String) = p(ctx).edit().putString("lastBackup_$id", v).apply()
}

/** server.properties を、行の順番やコメントを残したまま読み書きする */
class ServerProps(private val file: File) {
    private val lines: MutableList<String> = if (file.isFile) file.readLines().toMutableList() else mutableListOf()

    operator fun get(key: String): String? = lines.firstOrNull { !it.startsWith("#") && it.substringBefore('=').trim() == key }
        ?.substringAfter('=', "")?.trim()

    operator fun set(key: String, value: String) {
        val i = lines.indexOfFirst { !it.startsWith("#") && it.substringBefore('=').trim() == key }
        if (i >= 0) lines[i] = "$key=$value" else lines.add("$key=$value")
    }

    fun save() { file.parentFile?.mkdirs(); file.writeText(lines.joinToString("\n", postfix = "\n")) }

    companion object {
        fun of(ctx: Context, p: Profile) = ServerProps(File(Profiles.serverDir(ctx, p), "server.properties"))
    }
}

/** ワールドのバックアップ（zip） */
object Backup {

    data class Item(val file: File, val time: Long, val size: Long)

    /** 古いものを消すときに残しておくファイル（戻す途中のバックアップなど） */
    private val pinned = java.util.Collections.synchronizedSet(HashSet<String>())

    fun levelName(ctx: Context, p: Profile): String =
        if (p.type.isBedrock) "worlds" else ServerProps.of(ctx, p)["level-name"]?.ifEmpty { null } ?: "world"

    /** バックアップの対象（Paper の古い形式はネザーとエンドが別フォルダ） */
    fun worldDirs(ctx: Context, p: Profile): List<File> {
        val sd = Profiles.serverDir(ctx, p)
        // 統合版（PowerNukkitX）は worlds/ の下にワールドが並ぶので、まとめて1つとして扱う
        if (p.type.isBedrock) return listOf(File(sd, "worlds")).filter { it.isDirectory }
        val n = levelName(ctx, p)
        return listOf(n, "${n}_nether", "${n}_the_end").map { File(sd, it) }.filter { it.isDirectory }
    }

    fun list(ctx: Context, p: Profile): List<Item> =
        Profiles.backupDir(ctx, p).listFiles()?.filter { it.isFile && it.name.endsWith(".zip") }
            ?.map { Item(it, it.lastModified(), it.length()) }?.sortedByDescending { it.time } ?: emptyList()

    /** zip を作る。サーバーが動いている間は、呼ぶ側で save-off / save-all してから呼ぶ */
    @Synchronized
    fun create(ctx: Context, p: Profile, log: (String) -> Unit): Item? {
        val dirs = worldDirs(ctx, p)
        if (dirs.isEmpty()) { log("バックアップするワールドがまだありません"); return null }
        val sd = Profiles.serverDir(ctx, p)
        val bd = Profiles.backupDir(ctx, p)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var out = File(bd, "${levelName(ctx, p)}-$stamp.zip")
        var k = 2
        while (out.exists()) out = File(bd, "${levelName(ctx, p)}-$stamp-${k++}.zip")
        // 途中で失敗しても壊れた zip が一覧に出ないよう、別の名前で書いてから名前を変える
        val tmp = File(bd, out.name + ".part")
        try {
            ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
                for (d in dirs) {
                    d.walkTopDown().filter { it.isFile && it.name != "session.lock" }.forEach { f ->
                        zip.putNextEntry(ZipEntry(f.relativeTo(sd).invariantSeparatorsPath))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            if (!tmp.renameTo(out)) throw IllegalStateException("バックアップを保存できませんでした")
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        val keep = Settings.keepBackups(ctx).coerceAtLeast(1)
        list(ctx, p).filter { it.file != out }.drop(keep - 1)
            .filter { it.file.path !in pinned }.forEach { it.file.delete() }
        log("バックアップが終わりました（${formatBytes(out.length())}、${keep}個まで残します）")
        return Item(out, out.lastModified(), out.length())
    }

    /**
     * サーバーを止めた状態で呼ぶ。今のワールドのバックアップを作ってから、選んだ zip の中身に戻す。
     * 先に作るバックアップで、選んだ zip が古いものとして消されないようにしてある。
     */
    fun restoreSafely(ctx: Context, p: Profile, item: Item, log: (String) -> Unit) {
        val key = item.file.path
        pinned.add(key)
        try {
            create(ctx, p, log)
            restore(ctx, p, item, log)
        } finally {
            pinned.remove(key)
        }
    }

    /**
     * サーバーを止めた状態で呼ぶ。今のワールドを zip の中身に置き換える。
     * 先に別のフォルダへ全部取り出してから入れ替えるので、zip が壊れていても今のワールドは消えない。
     */
    @Synchronized
    fun restore(ctx: Context, p: Profile, item: Item, log: (String) -> Unit) {
        if (!item.file.isFile) throw IllegalStateException("バックアップのファイルが見つかりません: ${item.file.name}")
        val sd = Profiles.serverDir(ctx, p).canonicalFile
        val work = File(Profiles.dir(ctx, p), "restore-tmp").canonicalFile
        work.deleteRecursively(); work.mkdirs()
        try {
            var count = 0
            ZipInputStream(item.file.inputStream().buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val f = File(work, e.name).canonicalFile
                    if (!f.path.startsWith(work.path + File.separator)) continue // フォルダの外には書かない
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { zip.copyTo(it) }
                        count++
                    }
                }
            }
            val tops = work.listFiles()?.filter { it.isDirectory } ?: emptyList()
            if (count == 0 || tops.isEmpty()) throw IllegalStateException("バックアップの中にワールドがありません")
            // 取り出せたので入れ替える。zip に入っているワールドのフォルダと、今のワールドを消してから移す
            val names = tops.map { it.name }.toSet()
            worldDirs(ctx, p).filter { it.name !in names }.forEach { it.deleteRecursively() }
            for (t in tops) {
                val dest = File(sd, t.name)
                dest.deleteRecursively()
                if (!t.renameTo(dest)) {
                    t.copyRecursively(dest, overwrite = true)
                }
            }
            // zip のワールド名が今の設定と違うときは、zip の方に合わせる
            val main = tops.firstOrNull { File(it, "level.dat").isFile }?.name
            if (!p.type.isBedrock && main != null && main != levelName(ctx, p)) {
                ServerProps.of(ctx, p).apply { this["level-name"] = main; save() }
            }
        } finally {
            work.deleteRecursively()
        }
        log("バックアップ ${item.file.name} の状態に戻しました")
    }

    /** ほかの構成のワールドをコピーする（新しい構成を作るとき） */
    fun copyWorld(ctx: Context, from: Profile, to: Profile, log: (String) -> Unit) {
        // Java 版と統合版はワールドの形がまったく違うので、混ぜない（画面でも選べないようにしてある）
        if (from.type.isBedrock != to.type.isBedrock) {
            log("Java 版と統合版の間ではワールドをコピーできないので、新しいワールドで始めます")
            return
        }
        val target = Profiles.serverDir(ctx, to)
        val name = levelName(ctx, from)
        val dirs = worldDirs(ctx, from)
        if (dirs.isEmpty()) {
            log("「${from.name}」にはまだワールドがないので、新しいワールドで始めます")
            return
        }
        for (d in dirs) {
            d.copyRecursively(File(target, d.name), overwrite = true)
            File(target, d.name + "/session.lock").delete()
        }
        if (from.type == ServerType.PAPER && to.type != ServerType.PAPER) fromPaperLayout(File(target, name), log)
        if (!to.type.isBedrock) ServerProps(File(target, "server.properties")).apply { this["level-name"] = name; save() }
        log("「${from.name}」のワールドをコピーしました")
    }

    /**
     * Paper のワールドを、バニラ・MOD のサーバーで読める形にそろえる（Paper の移行手順のとおり）。
     * 26.1 より前: world_nether/DIM-1 と world_the_end/DIM1 を world の中へ。
     * 26.1 以降: dimensions/minecraft/overworld/data/minecraft の .dat を world/data/minecraft へ。
     */
    private fun fromPaperLayout(world: File, log: (String) -> Unit) {
        val parent = world.parentFile ?: return
        var moved = false
        for ((suffix, dim) in listOf("_nether" to "DIM-1", "_the_end" to "DIM1")) {
            val src = File(parent, world.name + suffix + "/" + dim)
            val dest = File(world, dim)
            if (src.isDirectory && !dest.exists()) {
                src.copyRecursively(dest)
                File(parent, world.name + suffix).deleteRecursively()
                moved = true
            }
        }
        val datSrc = File(world, "dimensions/minecraft/overworld/data/minecraft")
        val datDest = File(world, "data/minecraft")
        for (n in listOf("game_rules.dat", "scheduled_events.dat", "wandering_trader.dat", "weather.dat", "world_gen_settings.dat")) {
            val f = File(datSrc, n)
            if (f.isFile && !File(datDest, n).exists()) {
                datDest.mkdirs()
                f.copyTo(File(datDest, n))
                moved = true
            }
        }
        if (moved) log("Paper のワールドを、ほかの種類で読める形にそろえました")
    }
}
