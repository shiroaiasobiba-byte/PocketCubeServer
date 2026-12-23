package jp.shiroai.pocketcube

import android.content.Context
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * サーバー本体の起動・停止、ログ、参加中のプレイヤーなどをまとめて持つ。
 * 画面と常駐サービス（ServerService）の両方からこれを使う。画面を閉じても状態はここに残る。
 */
object ServerManager {

    enum class State(val label: String) {
        IDLE("停止中"),
        PREPARING("準備中"),
        STARTING("起動中"),
        RUNNING("動作中"),
        STOPPING("停止処理中"),
    }

    enum class Level { INFO, WARN, ERROR, APP }

    data class Line(val time: String, val text: String, val level: Level)
    data class Event(val time: Long, val text: String)

    /** 1回の起動の結果。code が null なら起動できなかった */
    data class RunResult(
        val code: Int?,
        val reachedRunning: Boolean,
        val userStopped: Boolean,
        val forceKilled: Boolean,
        val crashed: Boolean,
    )

    const val EULA_URL = "https://aka.ms/MinecraftEULA"
    const val PORT = 25565

    @Volatile var state = State.IDLE
        private set
    @Volatile var runningProfileId: String? = null
        private set
    @Volatile var startedAt = 0L
        private set
    @Volatile var tps: Double? = null
        private set
    @Volatile var lagWarnings = 0
        private set
    /** 停止のあと、もう一度起動するか（再起動ボタン） */
    @Volatile var restartRequested = false

    private val lines = ArrayDeque<Line>()
    private const val MAX_LINES = 3000
    private val events = ArrayDeque<Event>()
    /** 参加中のプレイヤー → 参加した時刻 */
    private val online = LinkedHashMap<String, Long>()

    private val logListeners = mutableListOf<(Line) -> Unit>()
    private val changeListeners = mutableListOf<() -> Unit>()

    @Volatile private var process: Process? = null
    @Volatile private var savedLatch: java.util.concurrent.CountDownLatch? = null

    // 1回の起動ごとに戻す印
    @Volatile private var stopRequested = false
    @Volatile private var stopping = false
    @Volatile private var forceKilled = false
    @Volatile private var crashSeen = false
    @Volatile private var oomWarned = false
    @Volatile private var startingNoticeShown = false

    /** 自動の再起動を待っているときの予定時刻（待っていなければ 0） */
    @Volatile var autoRestartAt = 0L
        private set
    private val restartLock = Object()
    /** 0: 待つ 1: すぐ再起動 -1: やめる */
    private var restartDecision = 0

    // コマンドは順番を守って別のスレッドで書き込む（画面を止めないため）
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "pc-cmd").apply { isDaemon = true } }
    private val watcher = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pc-cmd-watch").apply { isDaemon = true } }
    @Volatile private var lastServerLineAt = 0L
    @Volatile private var lastBusyNoticeAt = 0L

    // 使用メモリを調べるときに、前に見つけたプロセスを覚えておく
    @Volatile private var memPid: String? = null

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val joinRe = Regex("\\]: ([A-Za-z0-9_]{2,16}) joined the game")
    private val leftRe = Regex("\\]: ([A-Za-z0-9_]{2,16}) left the game")
    // 統合版（PowerNukkitX）: 「12:00:00 [Server Thread] [INFO] Shiro Neko がゲームに参加しました」。名前に空白が入ることがある
    private val bedrockJoinRe = Regex("\\] \\[INFO\\] ([A-Za-z0-9_][A-Za-z0-9_ ]{0,30}[A-Za-z0-9_]|[A-Za-z0-9_]) (?:joined the game|がゲームに参加しました)\\s*$")
    private val bedrockLeftRe = Regex("\\] \\[INFO\\] ([A-Za-z0-9_][A-Za-z0-9_ ]{0,30}[A-Za-z0-9_]|[A-Za-z0-9_]) (?:left the game|が退出しました)\\s*$")
    /** Minecraft の色の記号（§a など）。PowerNukkitX は色を切っても残すことがある */
    private val mcColor = Regex("\u00A7[0-9a-zA-Z]")
    private val tpsRes = listOf(
        Regex("Mean TPS: ([0-9.]+)"),
        Regex("TPS from last 1m, 5m, 15m: \\*?([0-9.]+)"),
        Regex("Overall\\s*:?\\s*([0-9.]+) TPS"),
        // PowerNukkitX の status
        Regex("Current TPS: ([0-9.]+)"),
    )
    private val mspt = Regex("Average time per tick: ([0-9.]+) ?ms")
    private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

    // ---- ログ ----

    fun log(text: String) = add(text, Level.APP)

    private fun add(text: String, level: Level) {
        val line = Line(synchronized(timeFmt) { timeFmt.format(Date()) }, text, level)
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        synchronized(logListeners) { logListeners.toList() }.forEach { it(line) }
    }

    fun allLines(): List<Line> = synchronized(lines) { lines.toList() }
    fun clearLog() = synchronized(lines) { lines.clear() }

    fun addLogListener(l: (Line) -> Unit) = synchronized(logListeners) { logListeners.add(l) }
    fun removeLogListener(l: (Line) -> Unit) = synchronized(logListeners) { logListeners.remove(l) }
    fun addChangeListener(l: () -> Unit) = synchronized(changeListeners) { changeListeners.add(l) }
    fun removeChangeListener(l: () -> Unit) = synchronized(changeListeners) { changeListeners.remove(l) }
    fun notifyChanged() = synchronized(changeListeners) { changeListeners.toList() }.forEach { it() }

    private fun setState(s: State) {
        state = s
        notifyChanged()
    }

    fun event(text: String) {
        synchronized(events) {
            events.addFirst(Event(System.currentTimeMillis(), text))
            while (events.size > 30) events.removeLast()
        }
        notifyChanged()
    }

    fun recentEvents(): List<Event> = synchronized(events) { events.toList() }

    fun onlinePlayers(): Map<String, Long> = synchronized(online) { LinkedHashMap(online) }

    val isLive get() = state == State.RUNNING || state == State.STARTING
    val isIdle get() = state == State.IDLE

    // ---- ファイル ----

    fun isEulaAccepted(ctx: Context, p: Profile): Boolean {
        val f = File(Profiles.serverDir(ctx, p), "eula.txt")
        return f.exists() && f.readLines().any { it.trim().equals("eula=true", ignoreCase = true) }
    }

    /** 利用者が画面のチェックボックスを操作したときだけ呼ぶ */
    fun writeEula(ctx: Context, p: Profile, accepted: Boolean) {
        // 統合版（PowerNukkitX）は Mojang のサーバーではないので、同じファイルに PowerNukkitX のライセンスへの同意を書く
        val what = if (p.type.isBedrock) "PowerNukkitX のライセンス（LGPL v3）: ${Catalog.PNX_LICENSE_URL}" else EULA_URL
        File(Profiles.serverDir(ctx, p), "eula.txt").writeText(
            "# $what\n# アプリの画面で利用者本人がチェックした結果\neula=$accepted\n"
        )
    }

    /** 同じ Wi-Fi の友達が接続するときのアドレス（Wi-Fi を先に）。統合版は 19132 */
    fun localAddress(port: Int = PORT): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { ni -> ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { it.hostAddress } }
            .firstOrNull()?.let { "$it:$port" }
    } catch (e: Exception) {
        null
    }

    // ---- 起動 ----

    /** サーバーを起動して、止まるまでログを流し続ける（終わるまで戻らない） */
    fun runServer(ctx: Context, p: Profile, memoryMb: Int): RunResult {
        val none = RunResult(null, false, false, false, false)
        synchronized(this) {
            if (state != State.IDLE) { log("今は ${state.label} なので起動できません"); return none }
            if (!p.installed || p.launch.isEmpty()) { log("この構成はまだ準備ができていません"); return none }
            if (!isEulaAccepted(ctx, p)) { log(if (p.type.isBedrock) "PowerNukkitX のライセンスに同意していないので起動できません" else "EULA に同意していないので起動できません"); return none }
            runningProfileId = p.id
            stopRequested = false; stopping = false; forceKilled = false
            crashSeen = false; oomWarned = false; startingNoticeShown = false
            memPid = null
            synchronized(online) { online.clear() }
            tps = null; lagWarnings = 0
            setState(State.STARTING)
        }
        var code: Int? = null
        var reached = false
        try {
            val dir = Profiles.serverDir(ctx, p)
            val runner = JavaRunner(ctx.filesDir, ctx.cacheDir, ::log)
            val xms = minOf(1024, memoryMb)
            val jvm = listOf(
                "-Dpocketcube.profile=${p.id}", "-Xms${xms}M", "-Xmx${memoryMb}M",
                // コンソールを普通の入出力にする（jline を使わない、色の記号を出さない）
                "-Dterminal.jline=false", "-Dterminal.ansi=false",
                // 日本語のチャットやコマンドが文字化けしないように
                "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
            )
            val pb = runner.processBuilder(p.java, jvm + p.launch, dir)
                ?: run { log("Java ${p.java} が見つかりません。ホームの「準備する」からもう一度準備してください"); return none }
            Profiles.touch(ctx, p)
            log("サーバーを起動します: ${p.description}（メモリ上限 ${memoryMb}MB）")
            Stability.preStartWarning(ctx, memoryMb)?.let { log("※ $it") }
            // 統合版: NetherNet の UDP ポートの固定と、playit の UDP トンネルのアドレスを pnx.yml に書く
            if (p.type.isBedrock) PnxConfig.prepare(ctx, p, ::log)
            event("サーバーを起動")
            val proc = pb.start()
            process = proc
            // 起動の途中で「停止」が押されていたら、ここで止める
            if (stopRequested) beginStop(proc)
            proc.inputStream.bufferedReader().forEachLine {
                onServerLine(it)
                if (state == State.RUNNING) reached = true
            }
            val c = proc.waitFor()
            code = c
            log("サーバーが終了しました（終了コード $c）")
            event(if (c == 0) "サーバーを停止" else "サーバーが終了（コード $c）")
            if (Stability.isKilled(c) && !forceKilled) log(Stability.KILLED_LOG)
        } catch (e: Exception) {
            log("サーバーでエラー: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            process = null
            startedAt = 0
            memPid = null
            synchronized(online) { online.clear() }
            setState(State.IDLE)
        }
        return RunResult(code, reached, stopRequested, forceKilled, crashSeen)
    }

    private fun onServerLine(raw0: String) {
        lastServerLineAt = System.currentTimeMillis()
        val raw1 = if (raw0.indexOf('\u001B') >= 0) raw0.replace(ansi, "") else raw0
        val raw = if (raw1.indexOf('\u00A7') >= 0) raw1.replace(mcColor, "") else raw1
        val level = when {
            raw.contains("/ERROR]") || raw.contains(" ERROR ") || raw.contains("/FATAL]") || raw.contains("[ERROR]") || raw.contains("[FATAL]") -> Level.ERROR
            raw.contains("/WARN]") || raw.contains(" WARN ") || raw.contains("[WARN]") -> Level.WARN
            else -> Level.INFO
        }
        add(raw, level)
        val done = (raw.contains("Done (") && raw.contains("help")) || raw.contains("起動完了(")
        if (state == State.STARTING && done) {
            startedAt = System.currentTimeMillis()
            setState(State.RUNNING)
            event("起動完了")
        }
        (joinRe.find(raw) ?: bedrockJoinRe.find(raw))?.let { m ->
            val name = m.groupValues[1]
            synchronized(online) { online[name] = System.currentTimeMillis() }
            event("$name が参加")
        }
        (leftRe.find(raw) ?: bedrockLeftRe.find(raw))?.let { m ->
            val name = m.groupValues[1]
            synchronized(online) { online.remove(name) }
            event("$name が退出")
        }
        if (raw.contains("Can't keep up!")) { lagWarnings++; notifyChanged() }
        for (re in tpsRes) re.find(raw)?.let { tps = it.groupValues[1].toDoubleOrNull(); notifyChanged() }
        mspt.find(raw)?.let { m -> m.groupValues[1].toDoubleOrNull()?.let { ms -> tps = minOf(20.0, 1000.0 / maxOf(ms, 0.1)); notifyChanged() } }
        if (raw.contains("Saved the game") || raw.contains("Saved the world") || raw.contains("世界を保存しました")) savedLatch?.countDown()
        if (raw.contains("This crash report has been saved to") || raw.contains("Encountered an unexpected exception")) crashSeen = true
        if (!oomWarned && raw.contains("java.lang.OutOfMemoryError")) {
            oomWarned = true
            log("メモリが足りなくなりました。設定でメモリ上限を上げるか、MOD やプラグインを減らしてください")
            event("メモリ不足")
        }
    }

    /** サーバーのコンソールにコマンドを送る（先頭の / は付けなくてよい）。書き込みは別のスレッドで順番に行う */
    fun sendCommand(cmd: String, echo: Boolean = true): Boolean {
        val p = process ?: run { log("サーバーが動いていません"); return false }
        val line = cmd.replace(Regex("[\\r\\n]"), " ").trim().removePrefix("/")
        if (line.isEmpty()) return false
        if (echo) add("> $line", Level.APP)
        val st = state
        if (echo && st == State.STARTING && !startingNoticeShown) {
            startingNoticeShown = true
            log("まだ起動中です。コマンドは起動が終わってから実行されます")
        }
        val sentAt = System.currentTimeMillis()
        writer.execute {
            try {
                val os = p.outputStream
                os.write((line + "\n").toByteArray(Charsets.UTF_8))
                os.flush()
            } catch (e: Exception) {
                if (process === p) log("コマンドを送れませんでした: ${e.message}")
            }
        }
        if (echo && st == State.RUNNING) watcher.schedule({ checkResponse(p, sentAt) }, 5, TimeUnit.SECONDS)
        return true
    }

    /** コマンドのあと5秒たってもサーバーから何も出ないとき、重いかもしれないと知らせる */
    private fun checkResponse(p: Process, sentAt: Long) {
        if (process !== p || state != State.RUNNING) return
        if (lastServerLineAt >= sentAt) return
        val now = System.currentTimeMillis()
        if (now - lastBusyNoticeAt < 15_000) return
        lastBusyNoticeAt = now
        val t = tps?.let { "（TPS ${"%.1f".format(it)}）" } ?: ""
        log("5秒たっても返事がありません。サーバーが重くて、コマンドの実行が遅れているかもしれません$t")
    }

    /** 種類に合った TPS のコマンド */
    fun tpsCommand(p: Profile): String = when (p.type) {
        ServerType.FORGE -> "forge tps"
        ServerType.NEOFORGE -> "neoforge tps"
        ServerType.PAPER -> "tps"
        ServerType.PNX -> "status"
        else -> "tick query"
    }

    /**
     * 利用者が止めるとき。動いていれば stop コマンド、起動中なら終了の合図を送る。
     * 90秒たっても止まらなければ強制終了。自動の再起動を待っているときはそれをやめる。
     */
    fun stop() {
        cancelAutoRestart()
        val st = state
        if (st != State.STARTING && st != State.RUNNING && st != State.STOPPING) return
        stopRequested = true
        val p = process
        if (p == null) {
            // プロセスを作る前（起動の直前）。できしだい runServer が止める
            if (st == State.STARTING) setState(State.STOPPING)
            return
        }
        beginStop(p)
    }

    private fun beginStop(p: Process) {
        synchronized(this) {
            if (stopping) return
            stopping = true
        }
        val wasRunning = state == State.RUNNING
        setState(State.STOPPING)
        if (wasRunning) {
            sendCommand("stop")
        } else {
            // 起動の途中はコマンドが読まれないので、終了の合図（SIGTERM）で止める。ワールドは保存される
            log("起動の途中なので、終了の合図を送って止めます")
            try { p.destroy() } catch (_: Exception) {}
        }
        Thread {
            if (!p.waitFor(90, TimeUnit.SECONDS)) {
                log("止まらないので強制終了します")
                forceKilled = true
                p.destroyForcibly()
            }
        }.start()
    }

    // ---- 自動の再起動の待ち ----

    /** 待ってから再起動するなら true、やめるなら false */
    fun waitAutoRestart(ms: Long): Boolean {
        synchronized(restartLock) {
            restartDecision = 0
            autoRestartAt = System.currentTimeMillis() + ms
        }
        notifyChanged()
        val go: Boolean
        synchronized(restartLock) {
            while (restartDecision == 0) {
                val left = autoRestartAt - System.currentTimeMillis()
                if (left <= 0) break
                try { (restartLock as Object).wait(left) } catch (e: InterruptedException) { restartDecision = -1 }
            }
            go = restartDecision >= 0
            restartDecision = 0
            autoRestartAt = 0
        }
        notifyChanged()
        return go
    }

    fun cancelAutoRestart() = decide(-1)
    fun restartNow() = decide(1)

    private fun decide(d: Int) {
        synchronized(restartLock) {
            if (autoRestartAt == 0L) return
            restartDecision = d
            (restartLock as Object).notifyAll()
        }
        if (d < 0) log("自動の再起動をやめました")
    }

    fun markPreparing(on: Boolean) {
        if (on && state == State.IDLE) setState(State.PREPARING)
        if (!on && state == State.PREPARING) setState(State.IDLE)
    }

    /** 動いている間にバックアップするとき: 保存を止めて書き出してから zip にする */
    fun backupWhileRunning(ctx: Context, p: Profile): Backup.Item? {
        if (process == null) return Backup.create(ctx, p, ::log)
        // 起動中はコマンドが実行されず、ワールドも書きかけなので待ってもらう
        if (state != State.RUNNING) { log("起動が終わってからバックアップしてください"); return null }
        val latch = java.util.concurrent.CountDownLatch(1)
        savedLatch = latch
        sendCommand("save-off", echo = false)
        // 統合版（PowerNukkitX）の save-all は引数を取らない。flush を付けると文法エラーで保存されない
        sendCommand(if (p.type.isBedrock) "save-all" else "save-all flush", echo = false)
        latch.await(60, TimeUnit.SECONDS)
        savedLatch = null
        return try {
            Backup.create(ctx, p, ::log)
        } finally {
            sendCommand("save-on", echo = false)
        }
    }

    // ---- 本体の様子 ----

    /** サーバーの Java の使用メモリ（MB）。/proc から目印付きのプロセスを探す（見つけたら覚えておく） */
    fun serverMemoryMb(): Int? {
        val id = runningProfileId ?: return null
        if (process == null) return null
        val mark = "pocketcube.profile=$id"
        memPid?.let { pid -> rssOf(File("/proc", pid), mark)?.let { return it } }
        val procs = File("/proc").listFiles() ?: return null
        for (d in procs) {
            if (d.name.toIntOrNull() == null) continue
            val mb = rssOf(d, mark) ?: continue
            memPid = d.name
            return mb
        }
        return null
    }

    private fun rssOf(d: File, mark: String): Int? {
        val cmd = try { File(d, "cmdline").readText() } catch (e: Exception) { return null }
        if (!cmd.contains(mark)) return null
        val rss = try { File(d, "status").readLines().firstOrNull { it.startsWith("VmRSS:") } } catch (e: Exception) { null }
        return rss?.filter { it.isDigit() }?.toLongOrNull()?.let { (it / 1024).toInt() }
    }
}
