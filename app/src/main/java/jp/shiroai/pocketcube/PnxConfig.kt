package jp.shiroai.pocketcube

import android.content.Context
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

/**
 * 統合版（PowerNukkitX）の設定ファイル pnx.yml を、行の順番やコメントを残したまま読み書きする。
 *
 * PowerNukkitX 3.0.8 の pnx.yml（okaeri-configs が書く YAML）の形:
 *   settings:            motd / maxPlayers / port / allowList / language ...
 *   gameplay-settings:   gamemode（0〜3）/ difficulty（0〜3）/ pvp ...
 *   network-settings:    enableQuery / nethernet: { udpPort, advertise-addresses, ... }
 *
 * 統合版 26.60 からは、接続が NetherNet（WebRTC）だけになった。
 *   - 接続の手続き（シグナリング）: TCP の 19132（サーバーのポート）
 *   - ゲームのデータ: UDP。udpPort が 0 のままだと、query が UDP の 19132 を使っているので
 *     毎回ちがう番号の UDP ポートになり、外からつなげない（PowerNukkitX も起動時に警告を出す）
 * なので、アプリは udpPort を 19133 に固定する。外から入れるとき（playit）は、
 * UDP トンネルの外向きのアドレスを advertise-addresses に入れる。
 */
object PnxConfig {

    fun file(ctx: Context, p: Profile) = File(Profiles.serverDir(ctx, p), "pnx.yml")

    private val keyRe = Regex("^( *)([A-Za-z0-9_.\\-]+):( .*)?$")

    /** path（例: settings → motd）の行の番号と字下げ。無ければ null */
    private fun find(lines: List<String>, path: List<String>): Pair<Int, Int>? {
        val stack = ArrayList<Pair<Int, String>>()
        for ((i, l) in lines.withIndex()) {
            val t = l.trimStart()
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("-")) continue
            val m = keyRe.matchEntire(l) ?: continue
            val ind = m.groupValues[1].length
            while (stack.isNotEmpty() && stack.last().first >= ind) stack.removeAt(stack.size - 1)
            stack.add(ind to m.groupValues[2])
            if (stack.size == path.size && stack.map { it.second } == path) return i to ind
        }
        return null
    }

    private fun unquote(v: String): String {
        val s = v.trim()
        return when {
            s.length >= 2 && s.startsWith("'") && s.endsWith("'") -> s.substring(1, s.length - 1).replace("''", "'")
            s.length >= 2 && s.startsWith("\"") && s.endsWith("\"") -> s.substring(1, s.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            else -> s
        }
    }

    /** 文字の値を YAML に書ける形にする（いつも ' で囲む） */
    fun quote(v: String) = "'" + v.replace(Regex("[\\r\\n]"), " ").replace("'", "''") + "'"

    /** 一行に書くリスト: ['a', 'b'] */
    fun list(items: List<String>) = if (items.isEmpty()) "[]" else items.joinToString(", ", "[", "]") { quote(it) }

    class Doc(val f: File) {
        val lines: MutableList<String> = if (f.isFile) f.readLines(Charsets.UTF_8).toMutableList() else mutableListOf()
        var dirty = false

        operator fun get(vararg path: String): String? {
            val (i, _) = find(lines, path.toList()) ?: return null
            val v = keyRe.matchEntire(lines[i])?.groupValues?.get(3)?.trim() ?: return null
            return unquote(v)
        }

        /** リストの値（一行の [a, b] でも、- で並べた形でも） */
        fun getList(vararg path: String): List<String>? {
            val (i, ind) = find(lines, path.toList()) ?: return null
            val v = keyRe.matchEntire(lines[i])?.groupValues?.get(3)?.trim().orEmpty()
            if (v.startsWith("[")) {
                return v.removePrefix("[").removeSuffix("]").split(",").map { unquote(it) }.filter { it.isNotEmpty() }
            }
            val out = ArrayList<String>()
            var j = i + 1
            while (j < lines.size) {
                val t = lines[j].trimStart()
                if (t.startsWith("- ") && lines[j].length - t.length >= ind) { out += unquote(t.removePrefix("- ")); j++ } else break
            }
            return out
        }

        /** raw はそのまま書く値（数字・true/false・quote() したもの・list() したもの）。キーが無ければ false */
        fun set(path: List<String>, raw: String): Boolean {
            val (i, ind) = find(lines, path) ?: return false
            val line = " ".repeat(ind) + path.last() + ": " + raw
            // 下に - で並んでいたリストの行は消す（一行の形に置きかえるので）
            var j = i + 1
            while (j < lines.size) {
                val t = lines[j].trimStart()
                if (t.startsWith("- ") && lines[j].length - t.length >= ind) lines.removeAt(j) else break
            }
            if (lines[i] != line) { lines[i] = line; dirty = true }
            return true
        }

        fun save() { if (dirty) { f.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8); dirty = false } }
    }

    fun open(ctx: Context, p: Profile) = Doc(file(ctx, p))

    /** 遊ぶ人の設定（画面で変えられるもの） */
    val DIFFICULTY = listOf("gameplay-settings", "difficulty")
    val GAMEMODE = listOf("gameplay-settings", "gamemode")
    val PVP = listOf("gameplay-settings", "pvp")
    val MAX_PLAYERS = listOf("settings", "maxPlayers")
    val MOTD = listOf("settings", "motd")
    val ALLOW_LIST = listOf("settings", "allowList")
    val PORT = listOf("settings", "port")
    private val UDP_PORT = listOf("network-settings", "nethernet", "udpPort")
    private val ADVERTISE = listOf("network-settings", "nethernet", "advertise-addresses")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pnx", Context.MODE_PRIVATE)

    /**
     * 起動の直前に呼ぶ（サービスの裏のスレッドから。名前の解決で通信することがある）。
     * - pnx.yml がまだ無い（初めての起動）ときは、必要なところだけの小さな pnx.yml を作る。
     *   PowerNukkitX は足りない項目を既定の値で埋めて書き直す。
     * - udpPort を 19133 に固定する（0 のときだけ。本人が別の番号にしていたらそのまま）
     * - playit の UDP トンネルがあれば、その外向きのアドレスを advertise-addresses に入れる
     */
    fun prepare(ctx: Context, p: Profile, log: (String) -> Unit) {
        try {
            val f = file(ctx, p)
            val udpPort = p.type.bedrockUdpPort
            val ext = externalAdvertise(ctx, udpPort, log)
            if (!f.isFile) {
                f.parentFile?.mkdirs()
                f.writeText(buildString {
                    append("settings:\n  language: jpn\n")
                    append("network-settings:\n  nethernet:\n    udpPort: $udpPort\n")
                    if (ext != null) append("    advertise-addresses: ${list(ext)}\n")
                }, Charsets.UTF_8)
                if (ext != null) prefs(ctx).edit().putString("adv_${p.id}", list(ext)).apply()
                return
            }
            val d = Doc(f)
            val cur = d[UDP_PORT[0], UDP_PORT[1], UDP_PORT[2]]?.toIntOrNull()
            if (cur == null || cur == 0) {
                if (!d.set(UDP_PORT, udpPort.toString())) log("pnx.yml に udpPort の項目が見つかりませんでした。外から入れないかもしれません")
            }
            // advertise-addresses は、アプリが書いたものだけ書きかえる（本人が手で書いたものは残す）
            val now = d.getList(ADVERTISE[0], ADVERTISE[1], ADVERTISE[2]).orEmpty()
            val ours = prefs(ctx).getString("adv_${p.id}", null)
            val mine = now.isEmpty() || list(now) == ours
            if (mine) {
                val want = ext.orEmpty()
                if (list(now) != list(want)) {
                    d.set(ADVERTISE, list(want))
                    prefs(ctx).edit().putString("adv_${p.id}", list(want)).apply()
                }
            } else if (ext != null) {
                log("pnx.yml の advertise-addresses が手で書きかえられているので、playit のアドレスは入れませんでした")
            }
            d.save()
        } catch (e: Exception) {
            log("pnx.yml を準備できませんでした: ${e.message}")
        }
    }

    /**
     * playit の UDP トンネルがあれば、ICE の候補に入れるアドレスのリスト。
     * 同じ Wi-Fi の人がそのままつなげるように、端末の Wi-Fi のアドレスも入れておく。
     */
    private fun externalAdvertise(ctx: Context, udpPort: Int, log: (String) -> Unit): List<String>? {
        val t = PlayitManager.bedrockUdpTunnel(ctx) ?: return null
        val host = t.host
        val port = t.port ?: return null
        val ip = try {
            InetAddress.getAllByName(host).filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress
        } catch (e: Exception) { null }
        if (ip == null) { log("playit の UDP トンネル（$host）の IP を調べられませんでした。外からは入れないかもしれません"); return null }
        if (t.localPort != null && t.localPort != udpPort) {
            log("※ playit の UDP トンネルのローカルポートが ${t.localPort} です。$udpPort にしてください")
        }
        val lan = ServerManager.localAddress(udpPort)
        log("外から入るための UDP のアドレス: $ip:$port（playit の UDP トンネル）")
        return listOfNotNull(lan, "$ip:$port")
    }
}
