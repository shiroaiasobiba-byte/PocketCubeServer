package jp.shiroai.pocketcube

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/** ホーム画面の5つのタブのうちの1つ */
abstract class Tab(val main: MainScreen, val p: Profile) {
    val act: MainActivity get() = main.act
    var savedScroll = 0
    abstract fun build(): View
    open fun onShow() {}
    open fun onHide() {}
    /** サーバーの状態が変わったとき（標準では作り直す） */
    open fun onChange() = rebuild()
    /** 数秒ごと */
    open fun tick() {}
    open fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
    fun rebuild() = main.reloadTab()

    /** スクロールするタブの土台 */
    fun page(body: LinearLayout.() -> Unit): View {
        val content = act.vbox(16, 8)
        content.body()
        content.gap(24)
        val scroll = act.scrollPage(content)
        scroll.viewTreeObserver.addOnScrollChangedListener { savedScroll = scroll.scrollY }
        val keep = savedScroll
        scroll.post { scroll.scrollTo(0, keep) }
        return scroll
    }

    fun <T> bg(work: () -> T, done: (Result<T>) -> Unit) {
        Thread {
            val r = runCatching(work)
            act.runOnUiThread { if (!act.isFinishing && !act.isDestroyed) done(r) }
        }.start()
    }

    /** コマンドを送ってから少しして作り直す（結果のファイルが書かれるのを待つ） */
    fun sendAndRefresh(cmd: String) {
        if (!ServerManager.isLive || ServerManager.runningProfileId != p.id) { act.toast("このワールドのサーバーが動いているときにできます"); return }
        ServerManager.sendCommand(cmd)
        Handler(Looper.getMainLooper()).postDelayed({ rebuild() }, 1500)
    }
}

/** Minecraft のユーザー名として正しいか（コマンドに混ぜても安全な文字だけ） */
fun isPlayerName(s: String) = Regex("^[A-Za-z0-9_]{2,16}$").matches(s)

/** 統合版のゲーマータグ（英数字・_・空白。前後に空白は無し） */
fun isBedrockName(s: String) = Regex("^[A-Za-z0-9_](?:[A-Za-z0-9_ ]{0,30}[A-Za-z0-9_])?$").matches(s)

/** コマンドに入れるときの名前。空白があるときは "" でくくる（統合版のゲーマータグ） */
fun commandName(s: String) = if (s.contains(' ')) "\"$s\"" else s

/**
 * ホーム（5つのタブ）。上にワールド名と状態、下にタブの切り替え。
 */
class MainScreen(act: MainActivity) : Screen(act) {
    companion object { var tabIndex = 0 }

    private val names = listOf("ホーム", "コンソール", "プレイヤー", "MOD", "設定")
    private val handler = Handler(Looper.getMainLooper())
    private var shown = false
    private var tab: Tab? = null
    private var profile: Profile? = null
    private lateinit var content: FrameLayout
    private lateinit var stateChip: TextView
    private val navItems = ArrayList<TextView>()

    // 変化が続いても0.25秒に1回は画面に出す（間引き）。ほかのスレッドから呼ばれる
    @Volatile private var changePending = false
    private val listener: () -> Unit = {
        if (!changePending) {
            changePending = true
            handler.postDelayed(changeRun, 250)
        }
    }
    private val changeRun = Runnable { changePending = false; updateTop(); tab?.onChange() }
    private val ticker = object : Runnable {
        override fun run() { tab?.tick(); handler.postDelayed(this, 5000) }
    }

    override fun build(): View {
        val p = Profiles.current(act)
        profile = p
        if (p == null) return frame("ワールドがありません", back = false) {
            add(act.button("はじめる") { act.reset(WelcomeScreen(act)) })
        }
        val outer = act.vbox()

        val top = act.hbox().apply { setPadding(act.dp(20), act.dp(14), act.dp(16), act.dp(10)) }
        val left = act.vbox()
        left.add(act.text(p.name + "  ▾", 18f, bold = true))
        left.add(act.text(p.description, 12f, C.TEXT3))
        left.clickable(10f) { act.push(WorldsScreen(act)) }
        top.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stateChip = act.chip("")
        top.addView(stateChip)
        outer.addView(top, lp())

        content = FrameLayout(act)
        outer.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val nav = act.hbox().apply {
            setBackgroundColor(C.SURFACE)
            setPadding(0, act.dp(6), 0, act.dp(8))
        }
        navItems.clear()
        names.forEachIndexed { i, n0 ->
            // 4番目のタブは、プラグインを入れる種類（Paper・統合版）では「プラグイン」と出す
            val n = if (i == 3 && p.type.addonWord != "MOD") p.type.addonWord else n0
            val t = act.text(n, 12f, C.TEXT2).apply {
                gravity = Gravity.CENTER
                setPadding(0, act.dp(10), 0, act.dp(10))
            }
            t.clickable(12f) { selectTab(i) }
            navItems += t
            nav.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        outer.addView(nav, lp())

        updateTop()
        selectTab(tabIndex.coerceIn(0, names.size - 1))
        return outer
    }

    private fun makeTab(i: Int, p: Profile): Tab = when (i) {
        0 -> HomeTab(this, p)
        1 -> ConsoleTab(this, p)
        2 -> PlayersTab(this, p)
        3 -> ModsTab(this, p)
        else -> SettingsTab(this, p)
    }

    fun selectTab(i: Int) {
        val p = profile ?: return
        if (shown) tab?.onHide()
        tabIndex = i
        val t = makeTab(i, p)
        tab = t
        content.removeAllViews()
        content.addView(t.build(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        navItems.forEachIndexed { j, v ->
            v.setTextColor(if (j == i) C.ACCENT else C.TEXT2)
            v.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, if (j == i) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            v.background = if (j == i) roundRect(C.ACCENT_DARK, 12f, act) else null
        }
        if (shown) t.onShow()
    }

    /** 今のタブの中身だけ作り直す */
    fun reloadTab() {
        val t = tab ?: return
        if (!::content.isInitialized) return
        content.removeAllViews()
        content.addView(t.build(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun updateTop() {
        if (!::stateChip.isInitialized) return
        val p = profile ?: return
        val mine = ServerManager.runningProfileId == p.id || Installer.progress.profileId == p.id
        val s = if (mine) ServerManager.state else ServerManager.State.IDLE
        stateChip.text = s.label
        val live = s == ServerManager.State.RUNNING
        stateChip.setTextColor(if (live) C.ACCENT else if (s == ServerManager.State.IDLE) C.TEXT2 else C.WARN)
        stateChip.background = roundRect(if (live) C.ACCENT_DARK else if (s == ServerManager.State.IDLE) C.SURFACE2 else C.WARN_BG, 10f, act)
    }

    override fun onShow() {
        shown = true
        ServerManager.addChangeListener(listener)
        handler.postDelayed(ticker, 5000)
        updateTop()
        tab?.onShow()
        tab?.onChange()
    }

    override fun onHide() {
        shown = false
        ServerManager.removeChangeListener(listener)
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(changeRun)
        changePending = false
        tab?.onHide()
    }

    override fun onBack(): Boolean {
        if (tabIndex != 0) { selectTab(0); return true }
        return false
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        tab?.onActivityResult(requestCode, resultCode, data)
    }
}

// ---- ホーム ----

class HomeTab(main: MainScreen, p: Profile) : Tab(main, p) {
    private var memMb: Int? = null

    override fun onShow() = tick()

    override fun tick() {
        bg({ ServerManager.serverMemoryMb() }) { r -> memMb = r.getOrNull(); rebuild() }
    }

    override fun build(): View = page {
        val mine = ServerManager.runningProfileId == p.id
        val otherRunning = !ServerManager.isIdle && ServerManager.runningProfileId != null && !mine
        val preparingHere = Installer.progress.running && Installer.progress.profileId == p.id
        val s = if (mine || preparingHere) ServerManager.state else ServerManager.State.IDLE
        val (temp, pct, charging) = ServerService.battery(act)

        // 状態とボタン
        val st = act.card()
        val head = act.hbox()
        head.addView(View(act).apply {
            background = roundRect(if (s == ServerManager.State.RUNNING) C.ACCENT else if (s == ServerManager.State.IDLE) C.TEXT3 else C.WARN, 6f, act)
        }, LinearLayout.LayoutParams(act.dp(12), act.dp(12)).apply { rightMargin = act.dp(10) })
        head.addView(act.text("サーバー${s.label}", 20f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (s == ServerManager.State.RUNNING && ServerManager.startedAt > 0) {
            head.addView(act.text(formatDuration(System.currentTimeMillis() - ServerManager.startedAt), 13f, C.TEXT2))
        }
        st.add(head)
        val waitingRestart = mine && s == ServerManager.State.IDLE && ServerManager.autoRestartAt > 0
        val hint = when (s) {
            ServerManager.State.IDLE -> when {
                waitingRestart -> "サーバーが落ちたので、まもなく自動で再起動します"
                needsSetup() -> "まだ準備が終わっていません"
                else -> "起動すると、同じWi-Fiの人が入れるようになります"
            }
            ServerManager.State.PREPARING -> "Java やサーバー本体を準備しています"
            ServerManager.State.STARTING -> if (p.type.isBedrock) "起動中です。初めての起動はワールドを作るので少しかかります" else "起動中です。MODが多いと数分かかります"
            ServerManager.State.RUNNING -> "入れます"
            ServerManager.State.STOPPING -> "ワールドを保存して止めています"
        }
        st.add(act.text(hint, 13f, C.TEXT2), lp().margins(act, t = 6))
        val btns = act.hbox()
        when (s) {
            ServerManager.State.IDLE -> {
                if (waitingRestart) {
                    btns.addView(act.button("今すぐ起動") { ServerService.send(act, ServerService.ACTION_START, p.id) },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, r = 8))
                    btns.addView(act.button("再起動しない", BtnStyle.SECONDARY) { ServerService.send(act, ServerService.ACTION_STOP) },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                } else if (needsSetup()) {
                    btns.addView(act.button("準備する") { act.push(SetupScreen(act, p.id)) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                } else {
                    val b = act.button("サーバーを起動") {
                        if (!ServerManager.isIdle) return@button
                        fun go() {
                            Profiles.setCurrent(act, p)
                            ServerService.send(act, ServerService.ACTION_START, p.id)
                        }
                        // 合わない MOD（Minecraft のバージョン違いなど）があれば先に知らせる
                        fun checkMods() {
                            if (p.type.addonDir == null) { go(); return }
                            bg({ Mods.problems(Mods.list(act, p), p) }) { r ->
                                val probs = r.getOrNull().orEmpty()
                                if (probs.isEmpty()) go()
                                else act.confirm("合わない${p.type.addonWord}があります", probs.take(6).joinToString("\n\n") +
                                    "\n\nこのまま起動すると止まることがあります。${p.type.addonWord}タブでオフにできます。", "このまま起動") { go() }
                            }
                        }
                        // メモリ上限が多すぎそうなら、先に確かめる
                        val warn = Stability.preStartWarning(act)
                        if (warn != null) act.confirm("メモリが足りないかもしれません", warn, "このまま起動") { checkMods() } else checkMods()
                    }
                    b.setEnabledLook(!otherRunning)
                    btns.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
            }
            ServerManager.State.STARTING, ServerManager.State.RUNNING -> {
                btns.addView(act.button("停止", BtnStyle.DANGER) {
                    val n = ServerManager.onlinePlayers().size
                    act.confirm("サーバーを止めますか？", if (n > 0) "${n}人が参加しています。ワールドを保存してから止めます。" else "ワールドを保存してから止めます。", "止める", danger = true) {
                        ServerService.send(act, ServerService.ACTION_STOP)
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, r = 8))
                btns.addView(act.button("再起動", BtnStyle.SECONDARY) {
                    act.confirm("再起動しますか？", "参加中の人はいったん切断されます。", "再起動する") {
                        ServerService.send(act, ServerService.ACTION_RESTART)
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            else -> btns.addView(act.button(if (s == ServerManager.State.STOPPING) "止めています…" else "準備しています…", BtnStyle.SECONDARY) {}.apply { setEnabledLook(false) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        st.add(btns, lp().margins(act, t = 14))
        add(st, lp().margins(act, b = 12))

        if (otherRunning) {
            val o = Profiles.get(act, ServerManager.runningProfileId)
            add(act.note("ほかのワールド「${o?.name ?: ""}」のサーバーが動いています。同時には動かせません。", warn = true), lp().margins(act, b = 8))
            if (o != null) add(act.button("「${o.name}」に切り替える", BtnStyle.SECONDARY) {
                Profiles.setCurrent(act, o); act.reset(MainScreen(act))
            }, lp().margins(act, b = 12))
        }

        if (temp != null && temp >= Settings.tempWarn(act)) {
            add(act.note("端末が熱くなっています（${"%.0f".format(temp)}℃）。カバーを外す、涼しい場所に置く、充電しながらなら充電器を外すなどを試してください。", warn = true), lp().margins(act, b = 12))
        }

        // アドレス
        add(act.sectionLabel("つなぎ方"))
        val ad = act.card(4).apply { setPadding(act.dp(16), act.dp(4), act.dp(16), act.dp(4)) }
        val lan = ServerManager.localAddress(p.type.defaultPort)
        ad.add(addrRow("同じWi-Fiから", lan ?: "Wi-Fi につながっていません", lan))
        if (p.type.isBedrock) {
            ad.add(act.text("統合版では「サーバー」タブ →「サーバーを追加」で、: の前をサーバーアドレス、後ろの数字をポートに入れてください。", 12f, C.TEXT3).apply { setPadding(0, 0, 0, act.dp(10)) })
        }
        ad.add(act.divider())
        val pub = PlayitManager.publicAddress(p.type.isBedrock)
        val phase = PlayitManager.phase(act)
        when {
            pub != null -> {
                ad.add(addrRow("外から（playit.gg）", pub, pub))
                // 統合版は UDP のトンネルもないと、手続きは通ってもゲームに入れない
                if (p.type.isBedrock && PlayitManager.bedrockUdpTunnel(act) == null)
                    ad.add(act.text("統合版は UDP のトンネル（ローカルのポート ${p.type.bedrockUdpPort}）も必要です。設定の「外部公開」を見てください。", 12f, C.WARN).apply { setPadding(0, 0, 0, act.dp(10)) })
            }
            phase == PlayitManager.Phase.RUNNING -> ad.add(addrRow("外から（playit.gg）", "アドレスを確認しています…", null))
            else -> ad.add(act.valueRow("外から", "設定する", if (phase == PlayitManager.Phase.READY) "連携済み。公開は止まっています" else "設定の「外部公開」で使えるようにできます") { main.selectTab(4) })
        }
        add(ad)

        // プレイヤー
        val online = if (mine) ServerManager.onlinePlayers() else emptyMap()
        add(act.sectionLabel("参加中（${online.size}人）"))
        val pc = act.card()
        if (online.isEmpty()) pc.add(act.text(if (mine && ServerManager.isLive) "まだ誰もいません" else "サーバーが動いているときに表示されます", 13f, C.TEXT2))
        else pc.add(act.text(online.keys.joinToString("、"), 15f))
        pc.clickable(16f) { main.selectTab(2) }
        add(pc)

        // 端末とサーバーの様子
        add(act.sectionLabel("様子"))
        val r1 = act.hbox()
        val memText = if (mine && memMb != null) "${"%.1f".format(memMb!! / 1024.0)} GB" else "—"
        r1.addView(stat("メモリ", memText, "上限 ${"%.1f".format(Settings.memoryMb(act) / 1024.0)} GB", null), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, r = 6))
        val tps = ServerManager.tps
        val tpsSub = when {
            !mine || !ServerManager.isLive -> "動いているときに測れます"
            ServerManager.lagWarnings > 0 -> "測る ・ 重いお知らせ ${ServerManager.lagWarnings}回"
            else -> "押すと測ります（20が最高）"
        }
        r1.addView(stat("TPS", if (mine && tps != null) "%.1f".format(tps) else "—", tpsSub) {
            if (mine && ServerManager.isLive) { ServerManager.sendCommand(ServerManager.tpsCommand(p)); act.toast("測っています。数秒で出ます") }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, l = 6))
        add(r1)
        gap(12)
        val r2 = act.hbox()
        r2.addView(stat("温度", temp?.let { "%.0f℃".format(it) } ?: "—", "${Settings.tempWarn(act)}℃ で知らせます", null), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, r = 6))
        r2.addView(stat("電池", pct?.let { "$it%" } ?: "—", if (charging) "充電中" else "充電していません", null), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, l = 6))
        add(r2)

        // 最近のできごと
        val ev = ServerManager.recentEvents().take(6)
        if (ev.isNotEmpty()) {
            add(act.sectionLabel("最近のできごと"))
            val ec = act.card(4).apply { setPadding(act.dp(16), act.dp(8), act.dp(16), act.dp(8)) }
            val f = SimpleDateFormat("H:mm", Locale.JAPAN)
            for (e in ev) {
                val row = act.hbox().apply { setPadding(0, act.dp(6), 0, act.dp(6)) }
                row.addView(act.text(f.format(Date(e.time)), 13f, C.TEXT3), LinearLayout.LayoutParams(act.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
                row.addView(act.text(e.text, 14f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                ec.add(row)
            }
            add(ec)
        }
    }

    private fun needsSetup() = !p.installed || !ServerManager.isEulaAccepted(act, p) ||
        JavaRunner(act.filesDir, act.cacheDir) {}.findJavaHome(p.java) == null

    private fun addrRow(label: String, value: String, copy: String?): View {
        val row = act.hbox().apply { setPadding(0, act.dp(12), 0, act.dp(12)) }
        val col = act.vbox()
        col.add(act.text(label, 13f, C.TEXT2))
        col.add(act.text(value, 16f, bold = copy != null).apply { setTextIsSelectable(copy != null) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (copy != null) row.addView(act.button("コピー", BtnStyle.TEXT) { act.copy("address", copy) })
        return row
    }

    private fun stat(label: String, value: String, sub: String, onClick: (() -> Unit)?): View {
        val c = act.card(14)
        c.add(act.text(label, 13f, C.TEXT2))
        c.add(act.text(value, 22f, bold = true), lp().margins(act, t = 2))
        c.add(act.text(sub, 12f, if (onClick != null) C.ACCENT else C.TEXT3), lp().margins(act, t = 2))
        if (onClick != null) c.clickable(16f, onClick)
        return c
    }
}

// ---- コンソール ----

class ConsoleTab(main: MainScreen, p: Profile) : Tab(main, p) {
    companion object {
        var filter = 0
        /** 送ったコマンド（新しい順、20個まで） */
        val history = ArrayList<String>()
        private const val MAX_VIEW_LINES = 1000
        private const val FLUSH_MS = 200L
    }

    private lateinit var scroll: ScrollView
    private lateinit var logView: TextView
    private lateinit var input: EditText
    private var count = 0
    private var histPos = -1
    private val ui = Handler(Looper.getMainLooper())
    private var listening = false
    private var wasHidden = false
    /** 作り直したときに最後に出した行。キューにこれより前の行が残っていたら捨てる（二重に出さない） */
    private var lastBuilt: ServerManager.Line? = null

    // ログはまとめて足す（1行ごとに画面を作り直すと、起動中などに画面が固まる）
    private val queue = ConcurrentLinkedQueue<ServerManager.Line>()
    private val flushPosted = AtomicBoolean(false)
    private val flushRun = Runnable { flush() }
    private val logListener: (ServerManager.Line) -> Unit = { line ->
        queue.add(line)
        // 選択中などで溜まりすぎたら古いほうを捨てる（全部 ServerManager に残っている）
        while (queue.size > 2000) queue.poll()
        if (flushPosted.compareAndSet(false, true)) ui.postDelayed(flushRun, FLUSH_MS)
    }

    override fun onChange() {} // ログはログのほうで足していく

    private fun pass(l: ServerManager.Line) = when (filter) {
        1 -> l.level == ServerManager.Level.WARN || l.level == ServerManager.Level.ERROR
        2 -> l.level == ServerManager.Level.APP
        else -> true
    }

    private fun color(l: ServerManager.Line) = when (l.level) {
        ServerManager.Level.WARN -> C.WARN
        ServerManager.Level.ERROR -> C.ERROR
        ServerManager.Level.APP -> C.ACCENT
        ServerManager.Level.INFO -> C.TEXT
    }

    override fun build(): View {
        val outer = act.vbox(16, 0)

        val filters = listOf("すべて", "警告とエラー", "アプリから")
        val fr = act.hbox()
        filters.forEachIndexed { i, n ->
            val c = act.chip(n, if (i == filter) C.ON_ACCENT else C.TEXT2, if (i == filter) C.ACCENT else C.SURFACE2)
            c.setPadding(act.dp(12), act.dp(6), act.dp(12), act.dp(6))
            c.clickable(10f) { filter = i; rebuild() }
            fr.addView(c, lp(ViewGroup.LayoutParams.WRAP_CONTENT).margins(act, r = 8))
        }
        fr.addView(act.weightSpacer())
        fr.addView(act.text("消す", 13f, C.TEXT3).apply {
            setPadding(act.dp(8), act.dp(6), act.dp(8), act.dp(6))
            clickable(10f) { ServerManager.clearLog(); rebuild() }
        })
        outer.addView(fr, lp().margins(act, t = 4, b = 8))

        logView = act.mono("", 11.5f).apply { setTextIsSelectable(true) }
        scroll = ScrollView(act).apply {
            background = roundRect(C.SURFACE, 12f, act)
            setPadding(act.dp(10), act.dp(8), act.dp(10), act.dp(8))
            addView(logView)
        }
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 足していける文字列にしておく（毎回 setText すると全部を並べ直すので重い）
        listen()
        queue.clear()
        val all = ServerManager.allLines()
        lastBuilt = all.lastOrNull()
        val first = SpannableStringBuilder()
        count = 0
        for (l in all.filter { pass(it) }.takeLast(600)) appendTo(first, l)
        logView.setText(first, TextView.BufferType.EDITABLE)
        scrollToEnd()

        // 作り直しても、打ちかけのコマンドは残す
        val typed = if (::input.isInitialized) input.text.toString() else ""
        input = act.input("コマンド（/ は付けなくてよい）", typed).apply { imeOptions = EditorInfo.IME_ACTION_SEND }
        histPos = -1

        val quick = listOf<Pair<String, () -> Unit>>(
            "前のコマンド" to { prevCommand() },
            "参加者 (list)" to { cmd("list") },
            "保存 (save-all)" to { cmd("save-all") },
            "昼にする" to { cmd("time set day") },
            "晴れにする" to { cmd("weather clear") },
            "TPSを測る" to { cmd(ServerManager.tpsCommand(p)) },
            "全員にメッセージ" to {
                act.ask("全員にメッセージ", "送る文") { m ->
                    val clean = m.replace(Regex("[\\r\\n]"), " ").trim()
                    if (clean.isNotEmpty()) cmd("say $clean")
                }
            },
        )
        outer.addView(act.chipRow(quick), lp().margins(act, t = 8))

        val row = act.hbox()
        fun send() {
            val c = input.text.toString().replace(Regex("[\\r\\n]"), " ").trim()
            if (c.isEmpty()) return
            if (cmd(c)) {
                history.remove(c)
                history.add(0, c)
                while (history.size > 20) history.removeAt(history.size - 1)
                histPos = -1
                input.setText("")
            }
        }
        // キーボードによっては「送信」ではなく Enter キーとして届くので、どちらでも送る
        input.setOnEditorActionListener { _, id, ev ->
            when {
                id == EditorInfo.IME_ACTION_SEND || id == EditorInfo.IME_ACTION_DONE || id == EditorInfo.IME_ACTION_GO -> { send(); true }
                ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) send()
                    true
                }
                else -> false
            }
        }
        // ＋: よく使うコマンドを選んで入力欄に入れる（送るのは自分で）
        row.addView(act.button("＋", BtnStyle.SECONDARY) { pickCommand() }.apply { setPadding(act.dp(16), act.dp(10), act.dp(16), act.dp(10)); textSize = 20f }, lp(ViewGroup.LayoutParams.WRAP_CONTENT).margins(act, r = 8))
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, r = 8))
        row.addView(act.button("送る") { send() })
        outer.addView(row, lp().margins(act, t = 8, b = 10))
        return outer
    }

    /** ＋ボタン: 種類 → コマンド →（必要なら）プレイヤーの順に選んで、入力欄に入れる */
    private fun pickCommand() {
        val groups = ConsoleCommands.groups(p)
        val names = groups.map { it.name } + (if (history.isNotEmpty()) listOf("前に送ったコマンド") else emptyList())
        act.choose("コマンドを選ぶ", names) { gi ->
            if (gi >= groups.size) {
                act.choose("前に送ったコマンド", history.toList()) { hi -> fillInput(history[hi]) }
                return@choose
            }
            val items = groups[gi].items
            act.choose(groups[gi].name, items.map { "${it.label}\n${it.template.replace(ConsoleCommands.PLAYER, "名前")}" }) { ci ->
                val t = items[ci].template
                if (!t.contains(ConsoleCommands.PLAYER)) { fillInput(t); return@choose }
                val online = if (ServerManager.runningProfileId == p.id) ServerManager.onlinePlayers().keys.toList() else emptyList()
                if (online.isEmpty()) { fillInput(t); return@choose }
                act.choose("だれに？", online + "名前は自分で入れる") { pi ->
                    if (pi < online.size) fillInput(t.replace(ConsoleCommands.PLAYER, commandName(online[pi]))) else fillInput(t)
                }
            }
        }
    }

    /** 入力欄に入れる。{p} が残っていればそこにカーソルを置く。送信はしない */
    private fun fillInput(t: String) {
        val at = t.indexOf(ConsoleCommands.PLAYER)
        val text = t.replace(ConsoleCommands.PLAYER, "")
        input.setText(text)
        input.setSelection(if (at >= 0) at else text.length)
        input.requestFocus()
        val imm = act.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        input.post { imm?.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
    }

    /** 前に送ったコマンドを入力欄に出す（押すたびにひとつ前へ） */
    private fun prevCommand() {
        if (history.isEmpty()) { act.toast("まだコマンドを送っていません"); return }
        histPos = (histPos + 1) % history.size
        input.setText(history[histPos])
        input.setSelection(input.text.length)
        input.requestFocus()
    }

    private fun cmd(c: String): Boolean {
        if (!(ServerManager.isLive && ServerManager.runningProfileId == p.id)) {
            act.toast("サーバーが動いているときに送れます"); return false
        }
        // stop は停止ボタンと同じ扱いにする（自動の再起動と区別するため）
        val ok = if (c.trim().removePrefix("/").trim().equals("stop", ignoreCase = true)) {
            ServerService.send(act, ServerService.ACTION_STOP); true
        } else ServerManager.sendCommand(c)
        // 自分の打ったコマンドはすぐ見えるように、下までスクロールして出す
        if (ok) { ui.removeCallbacks(flushRun); flushPosted.set(false); flush(forceBottom = true) }
        return ok
    }

    private fun appendTo(b: SpannableStringBuilder, l: ServerManager.Line) {
        val start = b.length
        if (count > 0 || start > 0) b.append('\n')
        b.append(l.time).append("  ").append(l.text)
        b.setSpan(ForegroundColorSpan(color(l)), start, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        count++
    }

    /** 溜まったログをまとめて画面に足す（画面のスレッドで呼ぶ） */
    private fun flush(forceBottom: Boolean = false) {
        flushPosted.set(false)
        if (!::logView.isInitialized) return
        // 文字を選んでいる間は足さない（選んだ所がずれないように）。少しあとでもう一度
        if (logView.hasSelection() && !forceBottom) {
            if (queue.isNotEmpty() && flushPosted.compareAndSet(false, true)) ui.postDelayed(flushRun, 500)
            return
        }
        val lines = ArrayList<ServerManager.Line>()
        while (true) lines.add(queue.poll() ?: break)
        lastBuilt?.let { last ->
            val i = lines.indexOfFirst { it === last }
            if (i >= 0) repeat(i + 1) { lines.removeAt(0) }
            lastBuilt = null
        }
        val add = SpannableStringBuilder()
        val before = count
        for (l in lines) if (pass(l)) appendTo(add, l)
        if (add.isEmpty()) { if (forceBottom) scrollToEnd(); return }
        val atBottom = forceBottom || scroll.scrollY + scroll.height >= logView.height - act.dp(60)
        val ed = logView.editableText ?: run { logView.setText(logView.text, TextView.BufferType.EDITABLE); logView.editableText }
        if (ed == null) return
        if (before == 0 && ed.isNotEmpty()) ed.append('\n')
        ed.append(add)
        if (count > MAX_VIEW_LINES) {
            // 古い行を落とす（3分の1ほど）
            val cut = ed.toString().indexOf('\n', ed.length / 3)
            if (cut > 0) { ed.delete(0, cut + 1); count = ed.count { it == '\n' } + 1 }
        }
        if (atBottom) scrollToEnd()
    }

    /** 一番下までスクロールする。fullScroll はフォーカスを動かして入力欄から外れるので使わない */
    private fun scrollToEnd() {
        // ScrollView は行き過ぎた分を自分で止めるので、下端より先を指定してよい
        scroll.post { scroll.scrollTo(0, logView.bottom + scroll.paddingBottom) }
    }

    private fun listen() {
        if (listening) return
        listening = true
        ServerManager.addLogListener(logListener)
    }

    override fun onShow() {
        listen()
        // 隠れている間に出たログは受け取っていないので、作り直して出す
        if (wasHidden) { wasHidden = false; rebuild() }
    }

    override fun onHide() {
        if (listening) ServerManager.removeLogListener(logListener)
        listening = false
        wasHidden = true
        ui.removeCallbacks(flushRun)
        flushPosted.set(false)
    }
}
