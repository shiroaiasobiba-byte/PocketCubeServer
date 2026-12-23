package jp.shiroai.pocketcube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 常駐サービス（フォアグラウンドサービス）。
 * 準備（ダウンロード・インストール）とサーバー本体はここから動かす。
 * 通知を出している間は Android に止められにくくなり、画面が消えても CPU と Wi-Fi が眠らないようにロックも取る。
 */
class ServerService : Service() {

    companion object {
        const val ACTION_SETUP = "setup"
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_RESTART = "restart"
        const val ACTION_COPY = "copy"
        const val ACTION_BACKUP = "backup"
        const val EXTRA_PROFILE = "profile"
        private const val CH_SERVER = "server"
        private const val CH_WARN = "warn"
        private const val CH_DONE = "done"
        private const val ID_MAIN = 1
        private const val ID_HEAT = 2
        private const val ID_BATT = 3
        private const val ID_BACKUP = 4
        private const val ID_KILLED = 5
        private const val ID_MEMORY = 6

        fun send(ctx: Context, action: String, profileId: String? = null) {
            val i = Intent(ctx, ServerService::class.java).setAction(action)
            if (profileId != null) i.putExtra(EXTRA_PROFILE, profileId)
            if (action == ACTION_STOP || action == ACTION_COPY) ctx.startService(i) else ctx.startForegroundService(i)
        }

        /** 本体の温度（℃）と電池（%）と充電中か */
        fun battery(ctx: Context): Triple<Float?, Int?, Boolean> {
            val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return Triple(null, null, false)
            val t = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }?.div(10f)
            val lvl = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val pct = if (lvl >= 0 && scale > 0) lvl * 100 / scale else null
            val st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
            return Triple(t, pct, charging)
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wifiLowLatency: WifiManager.WifiLock? = null
    @Volatile private var working = false
    @Volatile private var monitor: Thread? = null
    private var heatWarned = false
    private var battWarned = false
    private var memWarned = false
    private var limitWarned = false

    // 通知の作り直しは専用のスレッドで、間引いて行う（ログを読むスレッドを止めないため）
    private lateinit var notifThread: HandlerThread
    private lateinit var notifHandler: Handler
    @Volatile private var notifPending = false
    @Volatile private var memCache: Int? = null
    private val notifRun = Runnable {
        notifPending = false
        updateNotification()
    }

    private val changeListener: () -> Unit = { requestNotificationUpdate() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVER, "サーバーの状態", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_WARN, "本体の警告（温度・電池）", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "バックアップなどのお知らせ", NotificationManager.IMPORTANCE_DEFAULT))
        notifThread = HandlerThread("pc-notif").apply { start() }
        notifHandler = Handler(notifThread.looper)
        ServerManager.addChangeListener(changeListener)
    }

    /** 通知の更新を頼む（すでに頼んであれば何もしない。最短でも0.8秒おき） */
    private fun requestNotificationUpdate() {
        if (!working || notifPending) return
        notifPending = true
        notifHandler.postDelayed(notifRun, 800)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val profileId = intent?.getStringExtra(EXTRA_PROFILE)
        when (action) {
            ACTION_STOP -> {
                ServerManager.restartRequested = false
                ServerManager.stop()
                if (!working) stopSelf()
            }
            ACTION_RESTART -> {
                if (ServerManager.state == ServerManager.State.RUNNING || ServerManager.state == ServerManager.State.STARTING) {
                    ServerManager.restartRequested = true
                    ServerManager.stop()
                } else if (ServerManager.autoRestartAt > 0) {
                    ServerManager.restartNow()
                }
                if (!working) stopSelf()
            }
            ACTION_COPY -> {
                copyAddress()
                if (!working) stopSelf()
            }
            ACTION_BACKUP -> {
                goForeground()
                val p = Profiles.get(this, profileId)
                Thread {
                    if (p != null) backup(p)
                    if (!working) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                }.start()
            }
            ACTION_SETUP, ACTION_START -> {
                goForeground()
                if (working) {
                    // 自動の再起動を待っているところなら、待たずに起動する
                    if (action == ACTION_START && ServerManager.autoRestartAt > 0 &&
                        (profileId == null || profileId == ServerManager.runningProfileId)
                    ) {
                        ServerManager.restartNow()
                    } else {
                        ServerManager.log("ほかの処理が終わるまで待ってください")
                    }
                    return START_NOT_STICKY
                }
                val p = Profiles.get(this, profileId)
                if (p == null) {
                    ServerManager.log("構成が見つかりません")
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                    return START_NOT_STICKY
                }
                if (action == ACTION_START && Settings.chargingOnly(this) && !battery(this).third) {
                    ServerManager.log("「充電中だけ起動できるようにする」がオンなので、充電してから起動してください")
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                    return START_NOT_STICKY
                }
                working = true
                heatWarned = false; battWarned = false; memWarned = false; limitWarned = false
                acquireLocks()
                startMonitor()
                Thread {
                    try {
                        if (action == ACTION_SETUP) {
                            ServerManager.markPreparing(true)
                            try { Installer.setup(this, p) } finally { ServerManager.markPreparing(false) }
                        } else {
                            // 統合版（PowerNukkitX）で通信の部品がまだ無いとき（1.1.0-dev1 で作ったワールドなど）は先に準備する
                            var ok = true
                            if (Installer.pnxNeedsUpdate(this, p)) {
                                ServerManager.markPreparing(true)
                                try { ok = Installer.setup(this, p) } finally { ServerManager.markPreparing(false) }
                            }
                            if (ok) runWithRestart(Profiles.get(this, p.id) ?: p)
                        }
                    } finally {
                        // 準備だけのときは、手で動かしている外部公開まで止めない
                        if (action == ACTION_START) PlayitManager.stop()
                        working = false
                        monitor?.interrupt()
                        releaseLocks()
                        // 作りかけの通知の更新が、消したあとに出てこないようにする
                        notifHandler.removeCallbacks(notifRun)
                        notifPending = false
                        notifHandler.post {
                            // その間に次の起動が始まっていたら、通知もサービスも残す
                            if (!working) {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                getSystemService(NotificationManager::class.java).cancel(ID_MAIN)
                                stopSelf()
                            }
                        }
                    }
                }.start()
            }
            else -> if (!working) stopSelf()
        }
        return START_NOT_STICKY
    }

    /**
     * サーバーを動かす。再起動ボタンのときと、落ちたとき（自動の再起動がオンなら）はもう一度起動する。
     * 自動の再起動は 10分に3回まで。起動の途中で2回続けて落ちたらやめる。
     */
    private fun runWithRestart(p0: Profile) {
        var p = p0
        val crashes = ArrayList<Long>()
        var failedBoots = 0
        while (true) {
            ServerManager.restartRequested = false
            // 「起動と一緒に外部公開」がオンなら playit のエージェントも動かす
            if (PlayitManager.autoStart(this) && PlayitManager.secret(this) != null) PlayitManager.start(this)
            val t0 = System.currentTimeMillis()
            val r = ServerManager.runServer(this, p, Settings.memoryMb(this))
            p = Profiles.get(this, p.id) ?: p
            if (ServerManager.restartRequested) {
                ServerManager.log("再起動します")
                continue
            }
            val code = r.code ?: break
            if (r.userStopped) break
            if (code == 0 && !r.crashed) break
            // ここから先は落ちたとき
            if (Stability.isKilled(code) && !r.forceKilled) {
                notifyWarn(ID_KILLED, Stability.KILLED_TITLE, Stability.KILLED_BODY, withStop = false)
            }
            // この起動のあとにできたクラッシュレポート（MOD の競合など）
            val report = Crash.newestSince(this, p, t0 - 5_000)
            // ログから理由を探す（Fabric の「Incompatible mods」はクラッシュレポートを出さない）
            val reason = ServerManager.allLines().let { all ->
                // 今回の起動の分だけ（前の起動のログで間違えないように）
                val from = all.indexOfLast { it.level == ServerManager.Level.APP && it.text.startsWith("サーバーを起動します") }
                Crash.explain(all.drop(maxOf(0, from + 1)).filter { it.level != ServerManager.Level.APP }.map { it.text }, p)
            }
            failedBoots = if (r.reachedRunning) 0 else failedBoots + 1
            val now = System.currentTimeMillis()
            crashes.removeAll { now - it > Stability.RESTART_WINDOW_MS }
            val why = when {
                !Stability.autoRestart(this) -> null
                // 起動の途中でレポートが出たときは、MOD を直さないとまた同じところで落ちる
                reason?.modProblem == true && !r.reachedRunning -> "${p.type.addonWord}やサーバーが合わないため起動できませんでした。自動の再起動はしません。${p.type.addonWord}タブで直してから起動してください"
                report != null && !r.reachedRunning -> "起動の途中でクラッシュしたので、自動の再起動はしません。${p.type.addonWord}の組み合わせなどを直してから起動してください"
                failedBoots >= 2 -> "起動の途中で2回続けて止まったので、自動の再起動はしません。ログを確かめてください"
                crashes.size >= Stability.RESTART_MAX -> "10分の間に${Stability.RESTART_MAX}回落ちたので、自動の再起動はやめます"
                else -> ""
            }
            val restart = why == ""
            if (!why.isNullOrEmpty()) ServerManager.log(why)
            // 「ダウンしました。レポートを開きますか？」を画面と通知で知らせる
            Crash.reportDown(this, p, code, report, restart, reason)
            if (!restart) break
            crashes += now
            ServerManager.log("${Stability.RESTART_DELAY_MS / 1000}秒後に自動で再起動します（${crashes.size}回目）")
            ServerManager.event("落ちたので自動で再起動")
            if (!ServerManager.waitAutoRestart(Stability.RESTART_DELAY_MS)) break
            ServerManager.log("自動で再起動します")
        }
    }

    override fun onDestroy() {
        ServerManager.removeChangeListener(changeListener)
        monitor?.interrupt()
        releaseLocks()
        notifThread.quitSafely()
        super.onDestroy()
    }

    // ---- 見張り（温度・電池・毎日のバックアップ） ----

    private fun startMonitor() {
        monitor?.interrupt()
        val t = Thread {
            try {
                while (!Thread.currentThread().isInterrupted) {
                    memCache = ServerManager.serverMemoryMb()
                    checkDevice()
                    checkMemory()
                    checkDailyBackup()
                    requestNotificationUpdate()
                    Thread.sleep(15_000)
                }
            } catch (_: InterruptedException) {
            }
        }
        monitor = t
        t.start()
    }

    private fun checkDevice() {
        if (!ServerManager.isLive) return
        val (temp, pct, charging) = battery(this)
        val tw = Settings.tempWarn(this)
        if (temp != null && temp >= tw && !heatWarned) {
            heatWarned = true
            notifyWarn(ID_HEAT, "本体が熱くなっています（${temp.toInt()}℃）",
                "このまま続けると処理が遅くなることがあります。人数を減らすか、充電を外すと下がりやすいです。")
            ServerManager.event("本体が ${temp.toInt()}℃ になりました")
        } else if (temp != null && temp < tw - 3) heatWarned = false
        val bw = Settings.battWarn(this)
        if (pct != null && pct <= bw && !charging && !battWarned) {
            battWarned = true
            notifyWarn(ID_BATT, "電池が残り ${pct}% です", "充電しないと、サーバーが止まる前にワールドが保存されないことがあります。")
        } else if (pct != null && (pct > bw + 5 || charging)) battWarned = false
    }

    /** 端末のメモリが足りないとき、サーバーが上限に近いときに1回ずつ知らせる */
    private fun checkMemory() {
        if (!ServerManager.isLive) { limitWarned = false; return }
        val low = Stability.systemLow(this)
        if (low && !memWarned) {
            memWarned = true
            notifyWarn(ID_MEMORY, Stability.LOW_MEMORY_TITLE, Stability.LOW_MEMORY_BODY)
            ServerManager.log("※ ${Stability.LOW_MEMORY_TITLE}。${Stability.LOW_MEMORY_BODY}")
        } else if (!low) memWarned = false
        if (!limitWarned && ServerManager.state == ServerManager.State.RUNNING &&
            Stability.nearLimit(memCache, Settings.memoryMb(this))
        ) {
            limitWarned = true
            notifyWarn(ID_MEMORY, Stability.NEAR_LIMIT_TITLE, Stability.NEAR_LIMIT_BODY)
            ServerManager.log("※ ${Stability.NEAR_LIMIT_TITLE}。${Stability.NEAR_LIMIT_BODY}")
        }
    }

    private fun checkDailyBackup() {
        if (!Settings.autoBackup(this) || ServerManager.state != ServerManager.State.RUNNING) return
        val id = ServerManager.runningProfileId ?: return
        val now = Calendar.getInstance()
        if (now.get(Calendar.HOUR_OF_DAY) != 4) return
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        if (Settings.lastBackupDay(this, id) == today) return
        Settings.setLastBackupDay(this, id, today)
        val p = Profiles.get(this, id) ?: return
        ServerManager.log("毎日のバックアップを始めます")
        backup(p)
    }

    private fun backup(p: Profile) {
        try {
            val busy = ServerManager.isLive || ServerManager.state == ServerManager.State.STOPPING
            val item = if (ServerManager.runningProfileId == p.id && busy)
                ServerManager.backupWhileRunning(this, p) else Backup.create(this, p, ServerManager::log)
            if (item != null) {
                ServerManager.event("バックアップ完了（${formatBytes(item.size)}）")
                val n = Notification.Builder(this, CH_DONE)
                    .setSmallIcon(R.drawable.ic_stat_cube)
                    .setContentTitle("バックアップが終わりました")
                    .setContentText("${p.name} ・ ${formatBytes(item.size)} ・ ${Settings.keepBackups(this)}個まで残します")
                    .setContentIntent(openApp())
                    .setAutoCancel(true)
                    .build()
                getSystemService(NotificationManager::class.java).notify(ID_BACKUP, n)
            }
        } catch (e: Exception) {
            ServerManager.log("バックアップでエラー: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    // ---- 通知 ----

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE
    )

    private fun serviceIntent(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, ServerService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
    )

    private fun goForeground() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID_MAIN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID_MAIN, n)
        }
    }

    private fun updateNotification() {
        if (!working) return
        getSystemService(NotificationManager::class.java).notify(ID_MAIN, buildNotification())
    }

    private fun address(): String? {
        val p = Profiles.get(this, ServerManager.runningProfileId)
        val bedrock = p?.type?.isBedrock ?: false
        return PlayitManager.publicAddress(bedrock).takeIf { PlayitManager.isRunning() }
            ?: ServerManager.localAddress(p?.type?.defaultPort ?: ServerManager.PORT)
    }

    private fun buildNotification(): Notification {
        val s = ServerManager.state
        val players = ServerManager.onlinePlayers().size
        val title = if (s == ServerManager.State.RUNNING && ServerManager.startedAt > 0)
            "PocketCube Server ・ ${formatDuration(System.currentTimeMillis() - ServerManager.startedAt)}" else "PocketCube Server"
        val text = when (s) {
            ServerManager.State.RUNNING -> "サーバー動作中 ・ ${players}人が参加中"
            ServerManager.State.PREPARING -> "準備中: ${Installer.progress.loaderText.ifEmpty { Installer.progress.javaText }}"
            ServerManager.State.IDLE -> if (ServerManager.autoRestartAt > 0) "落ちたので、まもなく自動で再起動します" else s.label
            else -> s.label
        }
        val detail = buildList {
            memCache?.takeIf { ServerManager.isLive }?.let { add(String.format("メモリ %.1f / %.0f GB", it / 1024f, Settings.memoryMb(this@ServerService) / 1024f)) }
            address()?.let { add(it) }
        }.joinToString(" ・ ")
        val b = Notification.Builder(this, CH_SERVER)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_cube)
            .setContentIntent(openApp())
            .setOngoing(true)
        if (detail.isNotEmpty()) b.setStyle(Notification.BigTextStyle().bigText("$text\n$detail"))
        if (ServerManager.isLive) {
            val icon = Icon.createWithResource(this, R.drawable.ic_stat_cube)
            b.addAction(Notification.Action.Builder(icon, "停止", serviceIntent(ACTION_STOP, 10)).build())
            b.addAction(Notification.Action.Builder(icon, "アドレスをコピー", serviceIntent(ACTION_COPY, 11)).build())
        }
        return b.build()
    }

    private fun notifyWarn(id: Int, title: String, body: String, withStop: Boolean = true) {
        val icon = Icon.createWithResource(this, R.drawable.ic_stat_cube)
        val b = Notification.Builder(this, CH_WARN)
            .setSmallIcon(R.drawable.ic_stat_cube)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(openApp())
            .setAutoCancel(true)
        if (withStop) b.addAction(Notification.Action.Builder(icon, "停止", serviceIntent(ACTION_STOP, 12)).build())
        getSystemService(NotificationManager::class.java).notify(id, b.build())
    }

    private fun copyAddress() {
        val a = address() ?: return
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("address", a))
        Toast.makeText(this, "コピーしました: $a", Toast.LENGTH_SHORT).show()
    }

    // ---- ロック ----

    /**
     * 画面が消えても CPU と Wi-Fi が眠らないようにする。
     * HIGH_PERF は API 34 で非推奨だが、まだ効く端末が多いので取っておく。
     * API 29 以降は LOW_LATENCY も重ねて取る（画面が点いている間の遅延を減らす）。
     */
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketcube:server")
                .apply { setReferenceCounted(false); acquire() }
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (wifiLock == null) {
            wifiLock = try {
                wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pocketcube:wifi")
                    .apply { setReferenceCounted(false); acquire() }
            } catch (e: Exception) { null }
        }
        if (wifiLowLatency == null) {
            wifiLowLatency = try {
                wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "pocketcube:wifi-ll")
                    .apply { setReferenceCounted(false); acquire() }
            } catch (e: Exception) { null }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        wifiLowLatency?.let { if (it.isHeld) it.release() }
        wifiLowLatency = null
    }
}
