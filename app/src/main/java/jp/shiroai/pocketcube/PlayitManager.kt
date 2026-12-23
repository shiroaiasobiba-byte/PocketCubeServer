package jp.shiroai.pocketcube

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * playit.gg のトンネルで、家の外の友達からも接続できるようにする。
 *
 * - エージェント本体（playitd）は Termux User Repository の Android 向けビルドを使う。
 *   Java と同じく /system/bin/linker64 経由で起動する。
 * - アカウントとの連携（claim）は、playit 公式の CLI がやっているのと同じ手順を
 *   アプリの中でやる: コードを作る → 本人がブラウザで承認 → 秘密鍵を受け取る。
 * - 公開アドレスは、エージェントの鍵で playit の API に聞いて画面に出す。
 *
 * playit のアカウント作成・利用規約への同意・トンネル作成は本人がブラウザで行う。
 */
object PlayitManager {

    private const val API = "https://api.playit.gg"
    private const val AGENT_VERSION = "playit 1.0.6"
    /** ログの色付け用の制御文字（画面では □[32m のように見えてしまうので消す） */
    private val ANSI = Regex("\u001B\\[[0-9;?]*[A-Za-z]")

    enum class Phase(val label: String) {
        NOT_INSTALLED("未準備"),
        INSTALLING("ダウンロード中"),
        NOT_LINKED("アカウント未連携"),
        LINKING("ブラウザでの承認待ち"),
        READY("連携済み（停止中）"),
        RUNNING("外部公開中"),
    }

    @Volatile private var installing = false
    @Volatile private var linking = false
    @Volatile private var process: Process? = null
    @Volatile private var poller: Thread? = null
    /** 「連携をやめる」が押された */
    @Volatile private var claimCancelled = false

    /** 承認待ちの連携コード（タブを切り替えても「ページをもう一度開く」を出せるように、ここで持つ） */
    @Volatile var pendingClaimCode: String? = null
        private set

    /** 画面に出す公開アドレスなど（API から取れたもの） */
    @Volatile var addressText: String = ""
        private set

    /** 公開アドレス（トンネルが無ければ空） */
    @Volatile var addresses: List<String> = emptyList()
        private set

    /**
     * playit のトンネル1本。
     * proto は "tcp" / "udp" / "both"。localPort は API が教えてくれたときだけ入る。
     */
    data class Tunnel(val address: String, val kind: String, val proto: String, val localPort: Int?) {
        val host get() = address.substringBeforeLast(':')
        val port get() = address.substringAfterLast(':', "").toIntOrNull()
        /** 種類が分からないとき（API が port_type を返さないとき）は、これまでどおり TCP とみなす */
        val tcp get() = proto == "tcp" || proto == "both" || proto.isEmpty()
        val udp get() = proto == "udp" || proto == "both"
    }

    /** 使えるトンネル（無効になっているものは入れない） */
    @Volatile var tunnels: List<Tunnel> = emptyList()
        private set

    /**
     * Java 版のサーバーのアドレス: TCP のトンネル。Minecraft Java の種類か、ローカルが 25565 のものを先に。
     * 統合版（NetherNet）のアドレス: 友達が入れるのは TCP のトンネル（ローカル 19132）。
     *   UDP だけのトンネル（「Minecraft Bedrock」の種類も）は、ゲームのデータ用なのでここには出さない。
     */
    fun publicAddress(bedrock: Boolean? = null): String? {
        val ts = tunnels
        if (bedrock == null) return ts.firstOrNull()?.address
        return if (bedrock) bedrockTcp(ts)?.address
        else (ts.firstOrNull { it.tcp && it.localPort == 25565 }
            ?: ts.firstOrNull { it.tcp && it.kind.contains("java", true) }
            ?: ts.firstOrNull { it.tcp && it.localPort == null && !it.kind.contains("bedrock", true) })?.address
    }

    private fun bedrockTcp(ts: List<Tunnel>): Tunnel? =
        ts.firstOrNull { it.tcp && it.localPort == 19132 }
            ?: ts.firstOrNull { it.tcp && it.localPort == null && !it.kind.contains("java", true) }

    private fun bedrockUdp(ts: List<Tunnel>): Tunnel? =
        ts.firstOrNull { it.udp && it.localPort == 19133 }
            ?: ts.firstOrNull { it.udp && it.localPort == null && !it.kind.contains("bedrock", true) }
            ?: ts.firstOrNull { it.udp && it.localPort == null }

    /** 統合版のゲームのデータ用の UDP トンネル（最後に分かったもの。playit を止めていても覚えている） */
    fun bedrockUdpTunnel(ctx: Context): Tunnel? = bedrockUdp(tunnels.ifEmpty { savedTunnels(ctx) })

    /** 統合版用に、TCP と UDP のトンネルがそろっているか */
    fun bedrockReady(ctx: Context): Boolean {
        val ts = tunnels.ifEmpty { savedTunnels(ctx) }
        return bedrockTcp(ts) != null && bedrockUdp(ts) != null
    }

    private fun savedTunnels(ctx: Context): List<Tunnel> = try {
        val a = org.json.JSONArray(prefs(ctx).getString("tunnels", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Tunnel(o.getString("a"), o.optString("k"), o.optString("p"), if (o.has("l")) o.getInt("l") else null)
        }
    } catch (_: Exception) { emptyList() }

    private fun saveTunnels(ctx: Context, ts: List<Tunnel>) {
        val a = org.json.JSONArray()
        for (t in ts) a.put(JSONObject().put("a", t.address).put("k", t.kind).put("p", t.proto).apply { t.localPort?.let { put("l", it) } })
        prefs(ctx).edit().putString("tunnels", a.toString()).apply()
    }
    fun isRunning(): Boolean = process != null

    private val listeners = mutableListOf<() -> Unit>()
    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners.add(l) }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners.remove(l) }
    private fun changed() {
        synchronized(listeners) { listeners.toList() }.forEach { it() }
        ServerManager.notifyChanged()
    }

    private fun log(s: String) = ServerManager.log("[playit] $s")

    // ---- 場所 ----

    private fun baseDir(ctx: Context) = File(ctx.filesDir, "playit").apply { mkdirs() }
    private fun usrDir(ctx: Context) = File(baseDir(ctx), "usr")
    private fun secretFile(ctx: Context) = File(baseDir(ctx), "secret.txt")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("playit", Context.MODE_PRIVATE)

    fun binary(ctx: Context): File? =
        File(usrDir(ctx), "bin/playitd").takeIf { it.isFile && it.length() > 0 }

    fun secret(ctx: Context): String? =
        secretFile(ctx).takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    /** サーバー起動と一緒に外部公開も始めるか */
    fun autoStart(ctx: Context): Boolean = prefs(ctx).getBoolean("auto", false)
    fun setAutoStart(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("auto", on).apply()

    fun phase(ctx: Context): Phase = when {
        installing -> Phase.INSTALLING
        binary(ctx) == null -> Phase.NOT_INSTALLED
        linking -> Phase.LINKING
        secret(ctx) == null -> Phase.NOT_LINKED
        process != null -> Phase.RUNNING
        else -> Phase.READY
    }

    // ---- 1. エージェントのダウンロード ----

    fun install(ctx: Context) {
        if (installing) return
        installing = true
        changed()
        try {
            val repo = TermuxRepo(::log, TermuxRepo.TUR_BASE, TermuxRepo.TUR_INDEX_DIRS)
            val index = repo.loadIndex()
            val pkg = index["playit"] ?: throw IllegalStateException("一覧に playit が見つかりません")
            log("playit ${pkg.version}（約${pkg.size / 1_000_000}MB）をダウンロードします")
            if (pkg.depends.isNotEmpty()) log("※ 依存: ${pkg.depends.joinToString()}（Java のときに入った分で足りる想定）")
            val deb = File(ctx.cacheDir, "playit.deb")
            // 別の場所に展開してから入れ替える（途中で失敗しても、半端なものが残らないように）
            val staging = File(baseDir(ctx), "usr.new")
            try {
                repo.download(pkg, deb)
                staging.deleteRecursively()
                staging.mkdirs()
                DebExtractor(staging, ::log).extract(deb)
                if (!File(staging, "bin/playitd").let { it.isFile && it.length() > 0 }) {
                    log("展開しましたが bin/playitd が見つかりません")
                    return
                }
                stop()
                val usr = usrDir(ctx)
                usr.deleteRecursively()
                if (!staging.renameTo(usr)) throw IllegalStateException("展開したファイルを置けませんでした")
            } finally {
                deb.delete()
                staging.deleteRecursively()
            }
            val bin = binary(ctx) ?: run { log("bin/playitd が見つかりません"); return }
            log("準備できました: ${bin.path}")
            runOnce(ctx, listOf("--help"), 20)
        } catch (e: Throwable) {
            log("ダウンロードに失敗: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            installing = false
            changed()
        }
    }

    // ---- 2. アカウントとの連携 ----

    /** 連携用のコード（10文字の16進数）と、本人が開くページ */
    fun newClaimCode(): String {
        val b = ByteArray(5)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    fun claimUrl(code: String) = "https://playit.gg/claim/$code"

    /**
     * 本人がブラウザで承認するのを待って、秘密鍵を受け取って保存する（終わるまで戻らない）。
     * 10分たっても承認されなければあきらめる。
     */
    fun waitForClaim(ctx: Context, code: String) {
        synchronized(this) {
            if (linking) return
            linking = true
            claimCancelled = false
            pendingClaimCode = code
        }
        changed()
        try {
            log("ブラウザで次のページを開いて、ログインしてから承認してください: ${claimUrl(code)}")
            val endAt = System.currentTimeMillis() + 10 * 60_000
            var last = ""
            while (true) {
                if (claimCancelled) { log("連携をやめました"); return }
                if (System.currentTimeMillis() > endAt) { log("時間切れです。もう一度「連携」を押してください"); return }
                val res = try {
                    call("/claim/setup", JSONObject().put("code", code).put("agent_type", "assignable").put("version", AGENT_VERSION))
                } catch (e: Exception) {
                    log("通信エラー（再試行します）: ${e.message}")
                    Thread.sleep(3000); continue
                }
                val status = res.optString("status")
                val data = res.opt("data")?.toString() ?: ""
                if (status != "success") {
                    log("連携できませんでした: $status $data")
                    return
                }
                if (data != last) {
                    last = data
                    when (data) {
                        "WaitingForUserVisit" -> log("ページが開かれるのを待っています")
                        "WaitingForUser" -> log("ページで承認されるのを待っています")
                        "UserAccepted" -> log("承認されました")
                        "UserRejected" -> { log("承認されませんでした"); return }
                        else -> log("状態: $data")
                    }
                }
                if (data == "UserAccepted") break
                Thread.sleep(2000)
            }
            while (true) {
                if (claimCancelled) { log("連携をやめました"); return }
                if (System.currentTimeMillis() > endAt) { log("時間切れです"); return }
                val res = try {
                    call("/claim/exchange", JSONObject().put("code", code))
                } catch (e: Exception) {
                    // 一時的な通信エラーなら、もう一度試す
                    log("通信エラー（再試行します）: ${e.message}")
                    Thread.sleep(3000); continue
                }
                if (res.optString("status") == "success") {
                    val key = res.getJSONObject("data").getString("secret_key").trim()
                    if (key.isEmpty() || key.any { it.isWhitespace() }) throw IllegalStateException("受け取った鍵の形が正しくありません")
                    saveSecret(ctx, key)
                    log("連携できました。次は playit.gg のページで Minecraft Java のトンネルを作ってください（設定の「外部公開」に手順があります）")
                    return
                }
                Thread.sleep(2000)
            }
        } catch (e: Throwable) {
            log("連携中にエラー: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            linking = false
            pendingClaimCode = null
            changed()
        }
    }

    /** 承認待ちをやめる（数秒以内に止まる） */
    fun cancelClaim() {
        claimCancelled = true
    }

    /** 鍵はアプリの中（ほかのアプリからは読めない場所）に、自分だけ読めるようにして保存する */
    private fun saveSecret(ctx: Context, key: String) {
        val f = secretFile(ctx)
        val tmp = File(f.parentFile, "secret.tmp")
        tmp.writeText(key)
        tmp.setReadable(false, false); tmp.setReadable(true, true)
        tmp.setWritable(false, false); tmp.setWritable(true, true)
        if (!tmp.renameTo(f)) { f.writeText(key); tmp.delete() }
    }

    /** 保存した鍵を消す（別のアカウントでつなぎ直すとき）。playit.gg 側のエージェントはページで削除する */
    fun forget(ctx: Context) {
        stop()
        secretFile(ctx).delete()
        addressText = ""
        addresses = emptyList(); tunnels = emptyList()
        log("この端末に保存していた鍵を消しました。playit.gg のページに残ったエージェントは、そちらで削除できます")
        changed()
    }

    // ---- 3. 起動・停止 ----

    @Synchronized
    fun start(ctx: Context) {
        if (process != null) return
        val bin = binary(ctx) ?: run { log("先に playit を準備してください"); return }
        val key = secret(ctx) ?: run { log("先にアカウントと連携してください"); return }
        try {
            // 前に動かしたエージェントが残っていたら止める（アプリが落ちたときなど）
            killStale(bin)
            val sock = File(baseDir(ctx), "playitd.sock")
            sock.delete()
            val pb = processBuilder(ctx, bin, listOf(
                "--secret", key,
                "--socket-path", sock.path,
            ))
            val p = pb.start()
            process = p
            log("エージェントを起動しました")
            log("友達だけが入れるように、コマンド欄で whitelist on と whitelist add 名前 をおすすめします")
            changed()
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        // 鍵がログに出ることはない想定だが、念のため伏せる
                        log(line.replace(ANSI, "").replace(key, "****"))
                    }
                } catch (_: Exception) {
                }
                val code = try { p.waitFor() } catch (_: Exception) { -1 }
                log("エージェントが終了しました（終了コード $code）")
                if (process === p) {
                    process = null
                    poller?.interrupt()
                    poller = null
                    addresses = emptyList(); tunnels = emptyList()
                    addressText = ""
                }
                changed()
            }.start()
            startPolling(ctx, key)
        } catch (e: Exception) {
            log("エージェントを起動できませんでした: ${e.javaClass.simpleName}: ${e.message}")
            process = null
            changed()
        }
    }

    fun stop() {
        poller?.interrupt()
        poller = null
        addresses = emptyList(); tunnels = emptyList()
        addressText = ""
        val p = synchronized(this) { process.also { process = null } } ?: return
        p.destroy()
        Thread {
            try {
                if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
            } catch (_: InterruptedException) {
                p.destroyForcibly()
            }
        }.start()
        changed()
    }

    /**
     * 自分（このアプリ）が前に起動した playitd が残っていれば止める。
     * /proc から同じプログラムのパスで動いているものを探す（ほかのアプリのものは見えないし、触らない）。
     */
    private fun killStale(bin: File) {
        val mine = process
        val path = bin.path
        val me = android.os.Process.myPid()
        val dirs = File("/proc").listFiles() ?: return
        for (d in dirs) {
            val pid = d.name.toIntOrNull() ?: continue
            if (pid == me) continue
            val cmd = try { File(d, "cmdline").readBytes().toString(Charsets.UTF_8) } catch (_: Exception) { continue }
            // linker64 経由なので、2番目の引数がプログラムのパスになる
            val args = cmd.split('\u0000')
            if (args.size < 2 || args[1] != path) continue
            if (mine != null) continue
            try {
                android.os.Process.killProcess(pid)
                log("前に起動したままのエージェント（pid $pid）を止めました")
            } catch (_: Exception) {
            }
        }
    }

    /** 公開アドレスを API から取って画面に出す（動いている間、30秒ごと） */
    private fun startPolling(ctx: Context, key: String) {
        poller?.interrupt()
        val t = Thread {
            var lastShown = ""
            try {
                while (process != null && !Thread.currentThread().isInterrupted) {
                    val text = try { fetchAddresses(ctx, key) } catch (e: Exception) { "アドレスを取得できませんでした（${e.message}）" }
                    addressText = text
                    if (text != lastShown) {
                        lastShown = text
                        log(text.replace("\n", " / "))
                        changed()
                    }
                    Thread.sleep(30_000)
                }
            } catch (_: InterruptedException) {
            }
        }
        poller = t
        t.start()
    }

    private fun fetchAddresses(ctx: Context, key: String): String {
        val res = call("/v1/agents/rundata", JSONObject(), key)
        if (res.optString("status") != "success") {
            return "アドレスを取得できませんでした: ${res.optString("status")} ${res.opt("data")}"
        }
        val data = res.getJSONObject("data")
        val tunnels = data.optJSONArray("tunnels")
        val lines = mutableListOf<String>()
        val found = mutableListOf<Tunnel>()
        if (tunnels != null) {
            for (i in 0 until tunnels.length()) {
                val t = tunnels.getJSONObject(i)
                val addr = t.optString("display_address")
                val kind = t.optString("tunnel_type_display")
                // port_type: "tcp" / "udp" / "both"（playit の API の AgentTunnelV1）
                val proto = t.optString("port_type").lowercase()
                val off = if (t.isNull("disabled_reason")) "" else "（無効: ${t.optString("disabled_reason")}）"
                lines += "外から接続: $addr  [$kind${if (proto.isNotEmpty()) " / ${proto.uppercase()}" else ""}]$off"
                if (off.isEmpty() && addr.isNotEmpty()) found += Tunnel(addr, kind, proto, localPortOf(t))
            }
        }
        val pending = data.optJSONArray("pending")?.length() ?: 0
        if (pending > 0) lines += "準備中のトンネルが $pending 個あります（少し待つと出ます）"
        if (lines.isEmpty()) lines += "トンネルがまだありません。playit.gg でトンネルを作ってください（設定の「外部公開」に作り方があります）"
        this.tunnels = found
        addresses = found.map { it.address }
        saveTunnels(ctx, found)
        return lines.joinToString("\n")
    }

    // ---- 共通 ----

    /**
     * トンネルのローカルのポート。API の agent_config.fields に名前と値で入っていることがある
     * （名前が決まっていないので、port を含む名前で数字のものを探す。見つからなければ null）
     */
    private fun localPortOf(t: JSONObject): Int? {
        t.optInt("local_port", -1).takeIf { it in 1..65535 }?.let { return it }
        val fields = t.optJSONObject("agent_config")?.optJSONArray("fields") ?: return null
        for (i in 0 until fields.length()) {
            val o = fields.optJSONObject(i) ?: continue
            val n = o.optString("name").lowercase()
            if (n.contains("port") && n.contains("local")) o.optString("value").trim().toIntOrNull()?.takeIf { it in 1..65535 }?.let { return it }
        }
        return null
    }

    private fun processBuilder(ctx: Context, bin: File, args: List<String>): ProcessBuilder {
        val tmp = File(ctx.cacheDir, "tmp").apply { mkdirs() }
        val home = File(baseDir(ctx), "home").apply { mkdirs() }
        val pb = ProcessBuilder(listOf("/system/bin/linker64", bin.path) + args)
            .directory(baseDir(ctx))
            .redirectErrorStream(true)
        pb.environment().putAll(mapOf(
            "HOME" to home.path,
            "TMPDIR" to tmp.path,
            "LD_LIBRARY_PATH" to listOf(File(usrDir(ctx), "lib"), File(ctx.filesDir, "usr/lib")).joinToString(":") { it.path },
            "RUST_LOG" to "info",
            "NO_COLOR" to "1",
        ))
        return pb
    }

    /** 動作確認用に一度だけ実行して出力をログに出す */
    private fun runOnce(ctx: Context, args: List<String>, timeoutSec: Long) {
        val bin = binary(ctx) ?: return
        try {
            val p = processBuilder(ctx, bin, args).start()
            val reader = Thread { p.inputStream.bufferedReader().forEachLine { log("  " + it.replace(ANSI, "")) } }
            reader.start()
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                p.waitFor(5, TimeUnit.SECONDS)
            }
            reader.join(2000)
            val code = try { p.exitValue().toString() } catch (_: IllegalThreadStateException) { "不明" }
            log("動作確認の終了コード: $code（0 なら起動できています）")
        } catch (e: Exception) {
            log("動作確認で起動できませんでした: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun call(path: String, body: JSONObject, agentKey: String? = null): JSONObject {
        val conn = URL(API + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (agentKey != null) conn.setRequestProperty("Authorization", "Agent-Key $agentKey")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val stream = if (code < 400) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code == 429) throw IllegalStateException("混み合っています（HTTP 429）")
            return try { JSONObject(text) } catch (e: Exception) {
                throw IllegalStateException("HTTP $code: ${text.take(200)}")
            }
        } finally {
            conn.disconnect()
        }
    }
}
