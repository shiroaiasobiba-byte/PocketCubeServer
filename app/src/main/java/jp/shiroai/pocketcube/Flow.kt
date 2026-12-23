package jp.shiroai.pocketcube

import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.content.res.ColorStateList

// ---- 画面づくりの共通部分 ----

/** 重い処理を別スレッドで動かし、終わったら画面のスレッドで done を呼ぶ */
fun <T> Screen.bg(work: () -> T, done: (Result<T>) -> Unit) {
    Thread {
        val r = runCatching(work)
        act.runOnUiThread { if (!act.isFinishing && !act.isDestroyed) done(r) }
    }.start()
}

/** 戻るボタン・段階表示・見出しのある画面の土台 */
fun Screen.frame(
    title: String,
    sub: String? = null,
    step: String? = null,
    back: Boolean = true,
    bottom: View? = null,
    body: LinearLayout.() -> Unit,
): View {
    val ctx = act
    val outer = ctx.vbox()
    val top = ctx.hbox().apply {
        setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(20), 0)
        minimumHeight = ctx.dp(52)
    }
    if (back) {
        top.addView(ctx.text("←", 22f).apply {
            setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(6))
            clickable(20f) { act.back() }
        })
    }
    top.addView(ctx.weightSpacer())
    if (step != null) top.addView(ctx.text(step, 13f, C.TEXT3))
    outer.addView(top, lp())

    val content = ctx.vbox(20, 4)
    content.add(ctx.title(title))
    if (sub != null) content.add(ctx.text(sub, 14f, C.TEXT2), lp().margins(ctx, t = 6))
    content.gap(16)
    content.body()
    content.gap(24)
    val scroll = ctx.scrollPage(content)
    scroll.viewTreeObserver.addOnScrollChangedListener { savedScroll = scroll.scrollY }
    val keep = savedScroll
    scroll.post { scroll.scrollTo(0, keep) }
    outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    if (bottom != null) {
        val b = ctx.vbox(20, 12)
        b.addView(bottom, lp())
        outer.addView(b, lp())
    }
    return outer
}

/** 説明の入った小さな面（注意書きなど） */
fun android.content.Context.note(s: String, warn: Boolean = false): TextView =
    text(s, 13f, if (warn) C.WARN else C.TEXT2).apply {
        background = roundRect(if (warn) C.WARN_BG else C.SURFACE, 12f, this@note)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

/** 新しい構成を作る途中で決めたこと */
class Draft {
    var type: ServerType? = null
    var mc: String? = null
    var loader: String? = null
    var copyFrom: String? = null
    var name: String = ""
    var createdId: String? = null
}

/** 「ワールドをコピーして使う」を選んだとき、準備の画面でコピーするための覚え書き */
object PendingCopy {
    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE)
    fun set(ctx: android.content.Context, id: String, from: String) = prefs(ctx).edit().putString("copy_$id", from).apply()
    fun get(ctx: android.content.Context, id: String): String? = prefs(ctx).getString("copy_$id", null)
    fun clear(ctx: android.content.Context, id: String) = prefs(ctx).edit().remove("copy_$id").apply()
}

// ---- 起動アニメ ----

class SplashScreen(act: MainActivity) : Screen(act) {
    override fun build(): View = FrameLayout(act).apply {
        setBackgroundColor(C.BG)
        addView(SplashView(act) { act.afterSplash() }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
}

// ---- 初回: ようこそ ----

class WelcomeScreen(act: MainActivity) : Screen(act) {
    override fun build(): View {
        val start = act.button("はじめる") { act.push(PickTypeScreen(act, Draft())) }
        return frame("ようこそ", "スマホでマイクラのサーバー（Java版・統合版）を立てるアプリです。最初に3つだけ決めます。", back = false, bottom = start) {
            val steps = listOf(
                "遊び方を選ぶ" to "Java版ならバニラ・MODローダー（Forge・NeoForge・Fabric・Quilt）・Paper、統合版なら PowerNukkitX",
                "バージョンを選ぶ" to "遊ぶ Minecraft のバージョン。サーバーを動かす Java はアプリが決めます",
                "準備する" to "Java とサーバー本体をダウンロードして、利用規約やライセンスを確認します",
            )
            steps.forEachIndexed { i, (t, s) ->
                val row = act.hbox().apply { gravity = Gravity.TOP; setPadding(0, act.dp(10), 0, act.dp(10)) }
                row.addView(act.text("${i + 1}", 15f, C.ON_ACCENT, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = roundRect(C.ACCENT, 14f, act)
                }, LinearLayout.LayoutParams(act.dp(28), act.dp(28)).apply { rightMargin = act.dp(14) })
                val col = act.vbox()
                col.add(act.text(t, 16f, bold = true))
                col.add(act.text(s, 13f, C.TEXT2))
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                add(row)
            }
            gap(12)
            add(act.note("ダウンロードは数百MBになります。Wi-Fi のときの準備がおすすめです。"))
        }
    }
}

// ---- 2回目から: どうしますか？ ----

class StartScreen(act: MainActivity) : Screen(act) {
    override fun build(): View {
        val last = Profiles.current(act)
        return frame("どうしますか？", back = false) {
            add(act.choiceCard(
                "既存ワールドで遊ぶ",
                last?.let { "前回: ${it.name} ・ ${it.shortDesc}" },
                selected = false,
            ) { act.push(WorldsScreen(act)) })
            gap(12)
            add(act.choiceCard("新規ワールドを作る", "遊び方とバージョンを選んで、新しく準備します", selected = false) {
                act.push(PickTypeScreen(act, Draft()))
            })
            if (last != null && last.installed) {
                gap(20)
                add(act.button("前回のワールド（${last.name}）でホームへ", BtnStyle.TEXT) {
                    Profiles.setCurrent(act, last); act.reset(MainScreen(act))
                })
            }
        }
    }
}

// ---- ワールドの一覧 ----

class WorldsScreen(act: MainActivity) : Screen(act) {
    private val sizes = HashMap<String, Long>()
    private var sizing = false

    override fun build(): View {
        val profiles = Profiles.all(act).sortedByDescending { maxOf(it.lastPlayed, it.created) }
        val current = Profiles.current(act)
        if (!sizing && sizes.isEmpty() && profiles.isNotEmpty()) {
            sizing = true
            bg({ profiles.associate { it.id to Profiles.sizeOf(Profiles.dir(act, it)) } }) { r ->
                r.getOrNull()?.let { sizes.putAll(it); act.rebuild() }
            }
        }
        val newBtn = act.button("新規ワールドを作る", BtnStyle.SECONDARY) { act.push(PickTypeScreen(act, Draft())) }
        return frame("ワールド", "押すとそのワールドで遊びます。長押しで名前の変更・バックアップ・削除。", bottom = newBtn) {
            if (profiles.isEmpty()) add(act.note("まだワールドがありません。"))
            for (p in profiles) {
                val running = ServerManager.runningProfileId == p.id && !ServerManager.isIdle
                val c = act.card(14)
                val head = act.hbox()
                head.addView(act.text(p.name, 17f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                when {
                    running -> head.addView(act.chip("動作中", C.ACCENT, C.ACCENT_DARK))
                    p.id == current?.id -> head.addView(act.chip("前回"))
                    !p.installed -> head.addView(act.chip("準備がまだ", C.WARN, C.WARN_BG))
                }
                c.add(head)
                c.add(act.text(p.description, 13f, C.TEXT2), lp().margins(act, t = 4))
                val bits = mutableListOf<String>()
                if (p.type.addonDir != null) bits += "${p.type.addonWord} ${Profiles.addonCount(act, p)}個"
                bits += "最後に遊んだ日: ${formatDate(p.lastPlayed)}"
                sizes[p.id]?.let { bits += formatBytes(it) }
                c.add(act.text(bits.joinToString(" ・ "), 12f, C.TEXT3), lp().margins(act, t = 4))
                c.clickable(16f) { open(p) }
                c.setOnLongClickListener { menu(p); true }
                add(c, lp().margins(act, b = 10))
            }
        }
    }

    private fun open(p: Profile) {
        val runId = ServerManager.runningProfileId
        if (!ServerManager.isIdle && runId != null && runId != p.id) {
            act.toast("ほかのワールドのサーバーが動いています。止めてから切り替えてください")
            return
        }
        Profiles.setCurrent(act, p)
        if (p.installed && ServerManager.isEulaAccepted(act, p) && JavaRunner(act.filesDir, act.cacheDir) {}.findJavaHome(p.java) != null) act.reset(MainScreen(act))
        else act.push(SetupScreen(act, p.id))
    }

    private fun menu(p: Profile) {
        act.choose(p.name, listOf("名前を変える", "バックアップを作る", "削除する")) { i ->
            when (i) {
                0 -> act.ask("名前を変える", "名前", p.name) { n ->
                    if (n.isNotEmpty()) { p.name = n; Profiles.save(act, p); act.rebuild() }
                }
                1 -> { ServerService.send(act, ServerService.ACTION_BACKUP, p.id); act.toast("バックアップを始めました。終わると通知が出ます") }
                2 -> {
                    if (ServerManager.runningProfileId == p.id && !ServerManager.isIdle) {
                        act.toast("動いている間は削除できません"); return@choose
                    }
                    if (Installer.progress.running && Installer.progress.profileId == p.id) {
                        act.toast("準備が終わるまで削除できません"); return@choose
                    }
                    act.confirm("「${p.name}」を削除しますか？", "ワールド・${p.type.addonWord}・バックアップもすべて消えます。元に戻せません。", "削除する", danger = true) {
                        bg({ Profiles.delete(act, p) }) {
                            sizes.remove(p.id)
                            if (Profiles.all(act).isEmpty()) act.reset(WelcomeScreen(act)) else act.rebuild()
                        }
                    }
                }
            }
        }
    }
}

// ---- 1/3 遊び方を選ぶ ----

class PickTypeScreen(act: MainActivity, private val draft: Draft) : Screen(act) {
    override fun build(): View {
        val next = act.button("次へ") {
            if (draft.type == null) act.toast("どれかを選んでください")
            else act.push(PickVersionScreen(act, draft))
        }
        next.setEnabledLook(draft.type != null)
        return frame("どれで遊びますか？", step = "1 / 3", bottom = next) {
            val groups = listOf(
                "Java版・バニラ" to listOf(ServerType.VANILLA),
                "Java版・MODで遊ぶ" to listOf(ServerType.FORGE, ServerType.NEOFORGE, ServerType.FABRIC, ServerType.QUILT),
                "Java版・プラグインで遊ぶ" to listOf(ServerType.PAPER),
                "統合版で遊ぶ（スマホ・Switch など）" to listOf(ServerType.PNX),
            )
            for ((g, types) in groups) {
                add(act.sectionLabel(g))
                for (t in types) {
                    add(act.choiceCard(t.label, t.desc, draft.type == t) {
                        if (draft.type != t) { draft.type = t; draft.mc = null; draft.loader = null }
                        act.rebuild()
                    }, lp().margins(act, b = 8))
                }
            }
        }
    }
}

// ---- 2/3 バージョンを選ぶ ----

class PickVersionScreen(act: MainActivity, private val draft: Draft) : Screen(act) {
    private val type = draft.type ?: ServerType.FORGE
    private var versions: List<String>? = null
    private var error: String? = null
    private var loading = false
    private var showAll = false
    private var loaders: Catalog.Loaders? = null
    private var loadersFor: String? = null
    private var loaderError: String? = null

    override fun onShow() {
        // 失敗したあとは自動で読み直さない（作り直すたびに通信し続けてしまうため）。ボタンで読み直す
        if (versions == null && !loading && error == null) load()
        val mc = draft.mc
        if (mc != null && type.hasLoaderVersion && loadersFor != mc) loadLoaders(mc)
    }

    private fun load() {
        loading = true; error = null
        bg({ Catalog.gameVersions(type) }) { r ->
            loading = false
            r.onSuccess { versions = it }.onFailure { error = Catalog.friendlyError(it); ServerManager.log("バージョン一覧の読み込みに失敗: $it") }
            act.rebuild()
        }
    }

    private fun loadLoaders(mc: String) {
        loadersFor = mc; loaders = null; loaderError = null
        bg({ Catalog.loaderVersions(type, mc) }) { r ->
            if (draft.mc != mc) return@bg
            r.onSuccess {
                loaders = it
                if (draft.loader == null || draft.loader !in it.versions) draft.loader = it.recommended ?: it.versions.firstOrNull()
                if (it.versions.isEmpty()) loaderError = "このバージョン用の ${type.label} が見つかりませんでした"
            }.onFailure { loaderError = Catalog.friendlyError(it); ServerManager.log("${type.label} の一覧の読み込みに失敗: $it") }
            act.rebuild()
        }
    }

    private fun pick(v: String) {
        if (draft.mc == v) return
        draft.mc = v
        draft.loader = null
        if (draft.name.isEmpty() || draft.name.startsWith(type.label)) draft.name = if (type.isBedrock) "${type.label} ${Catalog.bedrockLabel(v)}" else "${type.label} $v"
        if (type.hasLoaderVersion) loadLoaders(v)
        act.rebuild()
    }

    override fun build(): View {
        val ready = draft.mc != null && (!type.hasLoaderVersion || draft.loader != null)
        val next = act.button("次へ") { if (ready) next() }
        next.setEnabledLook(ready)
        val sub = if (type.isBedrock) "統合版のバージョンです。遊ぶ人の統合版と同じものを選んでください（違うと入れません）"
            else "${type.label} で遊べるバージョンです（1.18 以降）"
        return frame("バージョンを選ぶ", sub, step = "2 / 3", bottom = next) {
            val vs = versions
            when {
                loading || (vs == null && error == null) -> add(act.note("一覧を読み込んでいます…"))
                error != null -> {
                    add(act.note("バージョンの一覧を読み込めませんでした。\n$error", warn = true))
                    gap(8)
                    add(act.button("もう一度読み込む", BtnStyle.SECONDARY) { load(); act.rebuild() })
                }
                vs != null -> versionList(vs)
            }
            val mc = draft.mc
            if (mc != null && type.hasLoaderVersion) {
                add(act.sectionLabel(type.loaderWord))
                val box = act.card(4).apply { setPadding(act.dp(16), act.dp(2), act.dp(16), act.dp(2)) }
                val ls = loaders
                when {
                    loaderError != null -> {
                        box.add(act.text(loaderError ?: "", 13f, C.WARN).apply { setPadding(0, act.dp(12), 0, act.dp(4)) })
                        box.add(act.button("もう一度読み込む", BtnStyle.TEXT) { loadLoaders(mc); act.rebuild() }, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                    ls == null -> box.add(act.text("読み込んでいます…", 13f, C.TEXT2).apply { setPadding(0, act.dp(12), 0, act.dp(12)) })
                    else -> {
                        val cur = draft.loader ?: ""
                        val sub = if (cur == ls.recommended) "おすすめのバージョン" else null
                        box.add(act.valueRow(cur, "変える", sub) {
                            val list = ls.versions.take(60)
                            act.choose(type.loaderWord, list.map { if (it == ls.recommended) "$it（おすすめ）" else it }) { i ->
                                draft.loader = list[i]; act.rebuild()
                            }
                        })
                    }
                }
                add(box)
            }
            worldSection()
            add(act.sectionLabel("名前"))
            val name = act.input("ワールドの名前", draft.name)
            name.onText { draft.name = it }
            add(name)
        }
    }

    private fun LinearLayout.versionList(vs: List<String>) {
        if (vs.isEmpty()) { add(act.note("使えるバージョンが見つかりませんでした。", warn = true)); return }
        val short = vs.take(6).toMutableList()
        if ((type == ServerType.FORGE || type == ServerType.FABRIC) && "1.20.1" in vs && "1.20.1" !in short) short += "1.20.1"
        draft.mc?.let { if (it in vs && it !in short) short += it }
        val shown = if (showAll) vs else short
        for (v in shown) {
            val java = Catalog.javaFor(type, v)
            val sub = if (java in Catalog.TESTED_JAVA) "Java $java" else "Java $java ・ このアプリではまだ試していない Java です"
            val tag = when {
                v == vs.first() -> "最新"
                v == "1.20.1" && (type == ServerType.FORGE || type == ServerType.FABRIC) -> "MODが多い"
                else -> null
            }
            val title = if (type.isBedrock) "統合版 ${Catalog.bedrockLabel(v)}" else "Minecraft $v"
            add(act.choiceCard(title, sub, draft.mc == v, tag) { pick(v) }, lp().margins(act, b = 8))
        }
        if (type.isBedrock) {
            add(act.text("統合版のバージョンは、ゲームのタイトル画面の右下で確かめられます。PowerNukkitX は統合版の更新から少し遅れて対応するので、最新の統合版にまだ対応していないことがあります。", 12f, C.TEXT3), lp().margins(act, t = 4, b = 8))
        }
        if (!showAll && vs.size > short.size) {
            add(act.button("ほかのバージョンを表示（全${vs.size}個）", BtnStyle.TEXT) { showAll = true; act.rebuild() })
        }
    }

    private fun LinearLayout.worldSection() {
        // さっき作った（まだ準備していない）構成は、作り直すときに消すのでコピー元にしない
        // Java 版と統合版はワールドの形が違うので、同じ側のワールドだけコピー元にできる
        val others = Profiles.all(act).filter { it.id != draft.createdId && it.type.isBedrock == type.isBedrock }
        if (others.isEmpty()) return
        add(act.sectionLabel("ワールド"))
        add(act.choiceCard("新しいワールドを作る", "まっさらなワールドから始めます", draft.copyFrom == null) {
            draft.copyFrom = null; act.rebuild()
        }, lp().margins(act, b = 8))
        val src = Profiles.get(act, draft.copyFrom)?.takeIf { it.id != draft.createdId }
        add(act.choiceCard(
            "今あるワールドをコピーして使う",
            src?.let { "コピー元: ${it.name}（${it.shortDesc}）。元のワールドはそのまま残ります" } ?: "どのワールドをコピーするか選びます",
            src != null,
        ) {
            act.choose("コピー元のワールド", others.map { "${it.name}（${it.shortDesc}）" }) { i ->
                val o = others[i]
                if (ServerManager.runningProfileId == o.id && !ServerManager.isIdle) {
                    act.toast("そのワールドのサーバーを止めてから選んでください")
                } else {
                    draft.copyFrom = o.id; act.rebuild()
                }
            }
        })
    }

    private fun next() {
        val mc = draft.mc ?: return
        if (draft.copyFrom == draft.createdId) draft.copyFrom = null
        val src = Profiles.get(act, draft.copyFrom)
        if (src != null && (src.type != type || src.mc != mc)) {
            val older = Catalog.compare(mc, src.mc) < 0
            val msg = buildString {
                append("「${src.name}」は ${src.shortDesc} のワールドです。${type.label} ${if (type.isBedrock) Catalog.bedrockLabel(mc) else mc} で開くと、")
                if (older) append("古いバージョンで開くことになるので、ワールドが読み込めなかったり壊れたりすることがあります。")
                else append("ブロックや持ち物が消えたり、ワールドの一部が作り直されたりすることがあります。")
                if (src.type.addonDir != null && src.type != type) append("${src.type.addonWord}のブロックは消えます。")
                append("\n\n元のワールドには手を付けず、コピーを使います。コピーの前に元のワールドのバックアップも作ります。")
            }
            act.confirm("別の${if (src.type != type) "種類" else "バージョン"}で開きます", msg, "コピーして進む") { create(mc) }
        } else {
            create(mc)
        }
    }

    private fun create(mc: String) {
        // 戻ってきて選び直したときは、さっき作った（まだ準備していない）構成を消してから作る
        Profiles.get(act, draft.createdId)?.let { old ->
            val busy = Installer.progress.running && Installer.progress.profileId == old.id
            if (!old.installed && !busy) { Profiles.delete(act, old); PendingCopy.clear(act, old.id) }
        }
        val name = draft.name.ifBlank { if (type.isBedrock) "${type.label} ${Catalog.bedrockLabel(mc)}" else "${type.label} $mc" }
        val p = Profiles.create(act, name, type, mc, if (type.hasLoaderVersion) draft.loader else null)
        draft.createdId = p.id
        draft.copyFrom?.let { PendingCopy.set(act, p.id, it) }
        Profiles.setCurrent(act, p)
        act.push(SetupScreen(act, p.id, step = "3 / 3"))
    }
}

// ---- 3/3 準備（Java・サーバー本体・EULA） ----

class SetupScreen(act: MainActivity, private val profileId: String, private val step: String? = null) : Screen(act) {
    private val handler = Handler(Looper.getMainLooper())
    private var autoStarted = false
    private var sentAt = 0L
    private var copying = false
    private var copyError: String? = null

    private lateinit var copyText: TextView
    private lateinit var javaText: TextView
    private lateinit var loaderText: TextView
    private lateinit var bar: ProgressBar
    private lateinit var errorBox: LinearLayout
    private lateinit var startBtn: TextView
    private lateinit var eula: CheckBox

    private val listener: () -> Unit = { act.runOnUiThread { refresh() } }
    private val ticker = object : Runnable {
        // ほかのサーバーが止まった・ほかの準備が終わったときにも、ここで準備を始められるようにする
        override fun run() { maybeStart(); refresh(); handler.postDelayed(this, 1000) }
    }

    private fun profile() = Profiles.get(act, profileId)
    private fun javaReady(p: Profile) = JavaRunner(act.filesDir, act.cacheDir) {}.findJavaHome(p.java) != null
    private fun mine() = Installer.progress.profileId == profileId

    override fun build(): View {
        val p = profile() ?: return frame("準備") { add(act.note("この構成が見つかりませんでした。", warn = true)) }
        startBtn = act.button("サーバーを起動") { start() }
        return frame("準備", p.description, step = step, bottom = startBtn) {
            if (PendingCopy.get(act, p.id) != null || copying) {
                val c = act.card()
                c.add(act.text("ワールドのコピー", 15f, bold = true))
                copyText = act.text("", 13f, C.TEXT2)
                c.add(copyText, lp().margins(act, t = 4))
                add(c, lp().margins(act, b = 10))
            } else {
                copyText = act.text("")
            }

            val j = act.card()
            j.add(act.text("Java ${p.java}", 15f, bold = true))
            javaText = act.text("", 13f, C.TEXT2)
            j.add(javaText, lp().margins(act, t = 4))
            if (p.java !in Catalog.TESTED_JAVA) {
                j.add(act.text("Java ${p.java} はこのアプリではまだ試していません。動かなかったら、ログを保存して送ってください。", 12f, C.WARN), lp().margins(act, t = 6))
            }
            add(j, lp().margins(act, b = 10))

            val l = act.card()
            l.add(act.text(if (p.type == ServerType.VANILLA) "サーバー本体" else p.type.label, 15f, bold = true))
            loaderText = act.text("", 13f, C.TEXT2)
            l.add(loaderText, lp().margins(act, t = 4))
            bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progressTintList = ColorStateList.valueOf(C.ACCENT)
                progressBackgroundTintList = ColorStateList.valueOf(C.LINE)
                indeterminateTintList = ColorStateList.valueOf(C.ACCENT)
            }
            l.add(bar, lp().margins(act, t = 8))
            add(l, lp().margins(act, b = 10))

            val bedrock = p.type.isBedrock
            val e = act.card()
            e.add(act.text(if (bedrock) "PowerNukkitX のライセンス（LGPL v3）" else "Minecraft の EULA（利用規約）", 15f, bold = true))
            e.add(act.text(
                if (bedrock) "PowerNukkitX は、最初の起動のときにライセンス（GNU LGPL v3）への同意を求めます。このアプリでは、その同意をこのチェックで行います。読んでから、同意するときだけチェックを入れてください。"
                else "サーバーを動かすには、Mojang の EULA に同意する必要があります。読んでから、同意するときだけチェックを入れてください。",
                13f, C.TEXT2), lp().margins(act, t = 4))
            eula = CheckBox(act).apply {
                text = if (bedrock) "ライセンスを読んで同意します" else "EULA を読んで同意します"
                setTextColor(C.TEXT)
                buttonTintList = ColorStateList.valueOf(C.ACCENT)
                isChecked = ServerManager.isEulaAccepted(act, p)
                setOnCheckedChangeListener { _, v ->
                    profile()?.let { ServerManager.writeEula(act, it, v) }
                    refresh()
                }
            }
            e.add(eula, lp().margins(act, t = 6))
            e.add(act.button(if (bedrock) "ライセンスを開く（ブラウザ）" else "EULA を開く（ブラウザ）", BtnStyle.TEXT) {
                act.openUrl(if (bedrock) Catalog.PNX_LICENSE_URL else ServerManager.EULA_URL)
            }, lp(ViewGroup.LayoutParams.WRAP_CONTENT))
            add(e, lp().margins(act, b = 10))

            errorBox = act.vbox()
            add(errorBox)

            add(act.text("友達を外から入れる設定（playit.gg）は、あとで設定の「外部公開」からできます。", 13f, C.TEXT3), lp().margins(act, t = 6))
        }
    }

    override fun onShow() {
        ServerManager.addChangeListener(listener)
        handler.post(ticker)
        maybeStart()
    }

    override fun onHide() {
        ServerManager.removeChangeListener(listener)
        handler.removeCallbacks(ticker)
    }

    private fun maybeStart() {
        val p = profile() ?: return
        if (copying || copyError != null) return
        // 頼んだのにまだ始まっていない（ほかの処理と重なって断られた）ときは、少し待ってから頼み直す
        if (autoStarted && (mine() || System.currentTimeMillis() - sentAt < 5000)) return
        if (Installer.progress.running) return
        if (!ServerManager.isIdle) return
        if (mine() && Installer.progress.error != null) return
        val from = Profiles.get(act, PendingCopy.get(act, p.id))
        if (from != null) {
            copyWorld(from, p); return
        }
        if (PendingCopy.get(act, p.id) != null) PendingCopy.clear(act, p.id)
        if (!p.installed || !javaReady(p)) {
            autoStarted = true; sentAt = System.currentTimeMillis()
            ServerService.send(act, ServerService.ACTION_SETUP, p.id)
        }
    }

    private fun copyWorld(from: Profile, to: Profile) {
        copying = true; copyError = null
        refresh()
        bg({
            Backup.create(act, from) { ServerManager.log(it) }
            Backup.copyWorld(act, from, to) { ServerManager.log(it) }
        }) { r ->
            copying = false
            r.onSuccess {
                PendingCopy.clear(act, to.id)
                maybeStart()
            }.onFailure { copyError = it.message ?: it.javaClass.simpleName; ServerManager.log("ワールドのコピーに失敗: $it") }
            refresh()
        }
    }

    private fun retry() {
        val p = profile() ?: return
        Installer.progress.error = null
        copyError = null
        autoStarted = false
        if (PendingCopy.get(act, p.id) != null) { maybeStart(); refresh(); return }
        autoStarted = true; sentAt = System.currentTimeMillis()
        ServerService.send(act, ServerService.ACTION_SETUP, p.id)
        refresh()
    }

    private fun refresh() {
        if (!::javaText.isInitialized) return
        val p = profile() ?: return
        val pr = Installer.progress
        val runningHere = pr.running && mine()
        val javaOk = javaReady(p)

        copyText.text = when {
            copying -> "「${Profiles.get(act, PendingCopy.get(act, p.id))?.name ?: ""}」のバックアップを作ってからコピーしています…"
            copyError != null -> "コピーできませんでした"
            PendingCopy.get(act, p.id) != null -> "準備の前にコピーします"
            else -> "コピーしました"
        }

        javaText.text = when {
            runningHere && !pr.javaDone -> pr.javaText.ifEmpty { "確認中" }
            javaOk -> "準備できています"
            else -> "まだ入っていません"
        }
        loaderText.text = when {
            runningHere -> pr.loaderText
            p.installed -> "準備できています"
            pr.error != null && mine() -> "途中で止まりました"
            !ServerManager.isIdle -> "ほかのサーバーが動いています。止めてから準備できます"
            else -> "これから準備します"
        }
        when {
            p.installed && !runningHere -> { bar.isIndeterminate = false; bar.progress = 1000 }
            runningHere && pr.loaderFraction in 0f..1f -> { bar.isIndeterminate = false; bar.progress = (pr.loaderFraction * 1000).toInt() }
            runningHere -> bar.isIndeterminate = true
            else -> { bar.isIndeterminate = false; bar.progress = 0 }
        }

        errorBox.removeAllViews()
        val err = copyError ?: if (mine() && !pr.running) pr.error else null
        if (err != null) {
            errorBox.add(act.note("準備がうまくいきませんでした。\n$err\n\nネットの状態を確かめてからやり直してください。続くときは、設定の「ログを保存」で保存したファイルを送ってください。", warn = true), lp().margins(act, b = 8))
            errorBox.add(act.button("もう一度やってみる", BtnStyle.SECONDARY) { retry() }, lp().margins(act, b = 8))
        }
        if (!ServerManager.isIdle && ServerManager.runningProfileId != p.id && !runningHere) {
            errorBox.add(act.button("動いているサーバーを止める", BtnStyle.DANGER) { ServerService.send(act, ServerService.ACTION_STOP) }, lp().margins(act, b = 8))
        }

        val ready = p.installed && javaOk && eula.isChecked && !runningHere && ServerManager.isIdle && !copying
        startBtn.setEnabledLook(ready)
        startBtn.text = when {
            runningHere || copying -> "準備しています…"
            p.installed && javaOk && !eula.isChecked -> if (p.type.isBedrock) "ライセンスに同意すると起動できます" else "EULA に同意すると起動できます"
            else -> "サーバーを起動"
        }
    }

    private fun start() {
        val p = profile() ?: return
        if (!(p.installed && javaReady(p) && eula.isChecked && ServerManager.isIdle && !copying)) return
        Profiles.setCurrent(act, p)
        ServerService.send(act, ServerService.ACTION_START, p.id)
        act.reset(MainScreen(act))
    }
}
