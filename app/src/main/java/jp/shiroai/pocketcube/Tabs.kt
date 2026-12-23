package jp.shiroai.pocketcube

import android.app.ActivityManager
import android.content.Context
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import org.json.JSONArray
import java.io.File
import java.util.zip.ZipFile

// ---- プレイヤー ----

class PlayersTab(main: MainScreen, p: Profile) : Tab(main, p) {

    private val bedrock get() = p.type.isBedrock
    private fun validName(n: String) = if (bedrock) isBedrockName(n) else isPlayerName(n)

    private fun names(file: String): List<String> = try {
        val f = File(Profiles.serverDir(act, p), file)
        if (!f.isFile) emptyList()
        else if (file.endsWith(".txt")) {
            // PowerNukkitX の white-list.txt・ops.txt は1行に1人
            f.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && isBedrockName(it) }
        } else {
            val a = JSONArray(f.readText())
            // 手で書き換えられたファイルに変な名前があっても、コマンドに混ぜないよう弾く
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.takeIf { n -> validName(n) } }
        }
    } catch (e: Exception) { emptyList() }

    private val live: Boolean get() = ServerManager.isLive && ServerManager.runningProfileId == p.id

    /**
     * このワールドのサーバーにだけコマンドを送る。名前は英数字と _ だけのものに限る
     * （改行などが混ざると別のコマンドとして実行されてしまうため）。
     */
    private fun player(verb: String, name: String) {
        if (!validName(name)) { act.toast("この名前では操作できません"); return }
        if (!live) { act.toast("サーバーが動いているときにできます"); return }
        sendAndRefresh("$verb ${commandName(name)}")
    }

    private fun askName(title: String, onOk: (String) -> Unit) {
        act.ask(title, if (bedrock) "ゲーマータグ" else "Minecraft のユーザー名") { n0 ->
            val n = n0.trim()
            if (validName(n)) onOk(n)
            else act.toast(if (bedrock) "ゲーマータグは英数字・_・空白で入れてください" else "ユーザー名は英数字と _ だけ、2〜16文字です")
        }
    }

    override fun build(): View = page {
        val live = this@PlayersTab.live
        val online = if (live) ServerManager.onlinePlayers() else emptyMap()

        add(act.sectionLabel("参加中（${online.size}人）"))
        val oc = act.card(4).apply { setPadding(act.dp(16), act.dp(4), act.dp(16), act.dp(4)) }
        if (online.isEmpty()) {
            oc.add(act.text(if (live) "まだ誰もいません" else "サーバーが動いているときに表示されます", 13f, C.TEXT2).apply { setPadding(0, act.dp(12), 0, act.dp(12)) })
        }
        for ((name, since) in online) {
            oc.add(act.valueRow(name, "操作", "参加してから ${formatDuration(System.currentTimeMillis() - since)}") {
                act.choose(name, listOf("OP（管理者）にする", "OPを外す", "キックする", "BANする")) { i ->
                    when (i) {
                        0 -> player("op", name)
                        1 -> player("deop", name)
                        2 -> act.confirm("$name をキックしますか？", "サーバーから切断します。また入ることはできます。", "キックする", danger = true) { player("kick", name) }
                        3 -> act.confirm("$name をBANしますか？", "解除するまで入れなくなります。", "BANする", danger = true) { player("ban", name) }
                    }
                }
            })
        }
        add(oc)

        // ホワイトリスト
        add(act.sectionLabel(if (bedrock) "許可リスト（ホワイトリスト）" else "ホワイトリスト"))
        val props = ServerProps.of(act, p)
        val wc = act.card(4).apply { setPadding(act.dp(16), act.dp(4), act.dp(16), act.dp(4)) }
        if (bedrock) {
            // PowerNukkitX はオン・オフを pnx.yml の settings.allowList に持つ。
            // 動いているときは allowlist on/off（PowerNukkitX がファイルにも書く）、止まっているときはファイルを直接書く
            val doc = PnxConfig.open(act, p)
            val on0 = doc[PnxConfig.ALLOW_LIST[0], PnxConfig.ALLOW_LIST[1]] == "true"
            wc.add(act.switchRow("許可リストを使う", "オンにすると、リストにいる人だけが入れます。外に公開するときはオンがおすすめです", on0) { on ->
                if (live) sendAndRefresh(if (on) "allowlist on" else "allowlist off")
                else {
                    val d = PnxConfig.open(act, p)
                    if (d.set(PnxConfig.ALLOW_LIST, on.toString())) d.save()
                    else act.toast("一度サーバーを起動してから変えてください")
                }
            })
        } else wc.add(act.switchRow("ホワイトリストを使う", "オンにすると、リストにいる人だけが入れます。外に公開するときはオンがおすすめです", props["white-list"] == "true") { on ->
            props["white-list"] = on.toString()
            // オンにしたとき、リストにいない人が入ったままにならないようにする
            if (on) props["enforce-whitelist"] = "true"
            props.save()
            if (live) ServerManager.sendCommand(if (on) "whitelist on" else "whitelist off")
        })
        val wl = names(if (bedrock) "white-list.txt" else "whitelist.json")
        for (n in wl) {
            wc.add(act.divider())
            wc.add(act.valueRow(n, "外す") { player(if (bedrock) "allowlist remove" else "whitelist remove", n) })
        }
        add(wc)
        add(act.button(if (bedrock) "許可リストに追加" else "ホワイトリストに追加", BtnStyle.TEXT) {
            if (!live) act.toast("サーバーが動いているときに追加できます")
            else askName(if (bedrock) "許可リストに追加（ゲーマータグ）" else "ホワイトリストに追加") { player(if (bedrock) "allowlist add" else "whitelist add", it) }
        }, lp(ViewGroup.LayoutParams.WRAP_CONTENT))

        // OP
        val ops = names(if (bedrock) "ops.txt" else "ops.json")
        add(act.sectionLabel("OP（管理者）"))
        val opc = act.card(4).apply { setPadding(act.dp(16), act.dp(4), act.dp(16), act.dp(4)) }
        if (ops.isEmpty()) opc.add(act.text("まだいません", 13f, C.TEXT2).apply { setPadding(0, act.dp(12), 0, act.dp(12)) })
        ops.forEachIndexed { i, n ->
            if (i > 0) opc.add(act.divider())
            opc.add(act.valueRow(n, "外す") { player("deop", n) })
        }
        add(opc)
        add(act.button("OPにする", BtnStyle.TEXT) {
            if (!live) act.toast("サーバーが動いているときにできます")
            else askName("OPにする") { player("op", it) }
        }, lp(ViewGroup.LayoutParams.WRAP_CONTENT))

        // BAN
        val bans = names("banned-players.json")
        if (bans.isNotEmpty()) {
            add(act.sectionLabel("BANした人"))
            val bc = act.card(4).apply { setPadding(act.dp(16), act.dp(4), act.dp(16), act.dp(4)) }
            bans.forEachIndexed { i, n ->
                if (i > 0) bc.add(act.divider())
                bc.add(act.valueRow(n, "解除") { player("pardon", n) })
            }
            add(bc)
        }
        if (!live) {
            gap(12)
            add(act.note("追加や解除は、サーバーが動いているときにできます。"))
        }
    }
}

// ---- MOD（Paper はプラグイン） ----

class ModsTab(main: MainScreen, p: Profile) : Tab(main, p) {
    companion object {
        const val REQ_ADD = 42
        /** 動いている間に変えたら、再起動をすすめる */
        var changedWhileRunning = false
    }

    private var mods: List<Mods.Mod>? = null
    /** 読み込みの番号。古い読み込みの結果で新しい一覧を上書きしないため */
    private var loadSeq = 0

    override fun onShow() = load()
    override fun onChange() {}

    private fun load() {
        val seq = ++loadSeq
        bg({ Mods.list(act, p) }) { r ->
            if (seq != loadSeq) return@bg
            mods = r.getOrNull() ?: emptyList()
            rebuild()
        }
    }

    override fun build(): View = page {
        val word = p.type.addonWord
        if (p.type.addonDir == null) {
            gap(8)
            add(act.note("バニラでは MOD を入れられません。MOD で遊ぶときは、新しいワールドで Forge・NeoForge・Fabric・Quilt のどれかを選んでください。"))
            gap(12)
            add(act.button("新規ワールドを作る", BtnStyle.SECONDARY) { act.push(PickTypeScreen(act, Draft())) })
            return@page
        }
        val list = mods
        if (list == null) { add(act.note("読み込んでいます…")); return@page }

        val live = ServerManager.isLive && ServerManager.runningProfileId == p.id
        add(act.text("$word ${list.size}個（有効 ${list.count { it.enabled }}個）", 17f, bold = true), lp().margins(act, t = 8, b = 8))

        if (changedWhileRunning && live) {
            add(act.note("変更は、サーバーを再起動すると反映されます。", warn = true), lp().margins(act, b = 8))
            add(act.button("今すぐ再起動", BtnStyle.SECONDARY) {
                changedWhileRunning = false
                ServerService.send(act, ServerService.ACTION_RESTART)
                rebuild()
            }, lp().margins(act, b = 12))
        }
        for (msg in Mods.problems(list, p)) add(act.note(msg, warn = true), lp().margins(act, b = 8))

        if (list.isEmpty()) {
            add(act.note("まだ入っていません。下のボタンから .jar ファイルを選んで追加できます。"))
        } else {
            val c = act.card(4).apply { setPadding(act.dp(16), act.dp(2), act.dp(16), act.dp(2)) }
            list.forEachIndexed { i, m ->
                if (i > 0) c.add(act.divider())
                val sub = buildString {
                    append(m.file.name.removeSuffix(".disabled"))
                    if (Mods.isLibrary(m, list)) append(" ・ ほかの${word}が使う部品")
                }
                val row = act.switchRow(m.name, sub, m.enabled) { on ->
                    if (Mods.setEnabled(m, on)) {
                        if (live) changedWhileRunning = true
                        load()
                    } else {
                        act.toast("切り替えられませんでした（同じ名前のファイルがあるかもしれません）")
                        load()
                    }
                }
                fun askDelete() {
                    val more = if (live) "\n動いているサーバーには、再起動すると反映されます。" else ""
                    act.confirm("${m.name} を削除しますか？", "ファイル ${m.file.name} を消します。元には戻せません。$more", "削除する", danger = true) {
                        if (m.file.delete()) { if (live) changedWhileRunning = true; act.toast("削除しました"); load() } else { act.toast("削除できませんでした"); load() }
                    }
                }
                row.setOnLongClickListener { askDelete(); true }
                // スイッチの左にゴミ箱
                val trash = android.widget.ImageView(act).apply {
                    setImageResource(R.drawable.ic_trash)
                    imageTintList = android.content.res.ColorStateList.valueOf(C.TEXT2)
                    contentDescription = "${m.name} を削除"
                    setPadding(act.dp(10), act.dp(10), act.dp(10), act.dp(10))
                    clickable(20f) { askDelete() }
                }
                row.addView(trash, row.childCount - 1, LinearLayout.LayoutParams(act.dp(44), act.dp(44)).margins(act, r = 4))
                c.add(row)
            }
            add(c)
            add(act.text("ゴミ箱か長押しで削除できます。止めるだけならスイッチでオフにしてください。", 12f, C.TEXT3), lp().margins(act, t = 6))
        }

        gap(16)
        add(act.button("${word}を追加（.jar を選ぶ）") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            try { act.startActivityForResult(i, REQ_ADD) } catch (e: Exception) { act.toast("ファイルを選ぶ画面を開けませんでした") }
        })
        gap(12)
        val tip = when (p.type) {
            ServerType.PAPER -> "Paper のプラグイン（.jar）を、Minecraft ${p.mc} に合うものから選んでください。"
            ServerType.PNX -> "PowerNukkitX のプラグイン（.jar）を入れられます。Paper や Nukkit-MOT 用のプラグインは動かないことが多いので、PowerNukkitX の Plugin Hub などで「PowerNukkitX」用と書かれたものを選んでください。"
            ServerType.FABRIC, ServerType.QUILT -> "Modrinth や CurseForge で「${if (p.type == ServerType.QUILT) "Quilt か Fabric" else "Fabric"}」と「${p.mc}」に合うファイルを選んでください。多くの MOD は Fabric API も必要です。サーバーに入れるのは、サーバーでも動く MOD だけです。"
            else -> "Modrinth や CurseForge で「${p.type.label}」と「${p.mc}」に合うファイルを選んでください。サーバーに入れるのは、サーバーでも動く MOD だけです（見た目だけの MOD はスマホ側には要りません）。"
        }
        add(act.text(tip, 13f, C.TEXT2))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_ADD || resultCode != android.app.Activity.RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris += cd.getItemAt(i).uri }
        if (uris.isEmpty()) data.data?.let { uris += it }
        if (uris.isEmpty()) return
        val live = ServerManager.isLive && ServerManager.runningProfileId == p.id
        // 入れたあと、このワールドに合うか（ローダー・Minecraft のバージョン）も確かめる
        bg({
            uris.map { u ->
                val (err, file) = Mods.addFile(act, p, u)
                val warn = file?.let { f -> Mods.fitProblem(Mods.inspect(f), p) }
                Triple(err, file, warn)
            }
        }) { r ->
            val results = r.getOrNull() ?: listOf(Triple("追加できませんでした", null, null))
            val ok = results.count { it.first == null }
            val errors = results.mapNotNull { it.first }
            val warns = results.mapNotNull { it.third }
            when {
                errors.isEmpty() && warns.isEmpty() -> act.toast("${ok}個追加しました")
                ok == 0 && errors.size == 1 -> act.toast(errors[0])
                else -> {
                    val msg = buildString {
                        if (warns.isNotEmpty()) append("合わないかもしれないもの:\n" + warns.joinToString("\n") + "\n\nスイッチでオフにするか、長押しで削除できます。")
                        if (errors.isNotEmpty()) { if (isNotEmpty()) append("\n\n"); append("入れられなかったもの:\n" + errors.joinToString("\n")) }
                    }
                    act.confirm("${ok}個追加しました", msg, "OK") {}
                }
            }
            if (ok > 0 && live) changedWhileRunning = true
            load()
        }
    }
}

// ---- 設定 ----

class SettingsTab(main: MainScreen, p: Profile) : Tab(main, p) {
    companion object {
        const val REQ_LOG = 43
        const val REQ_IMPORT = 44
        const val REQ_EXPORT = 45
        /** Android 12L〜13 の「子プロセスを止める仕組み」を切る。戻すときは false を true に */
        private const val PHANTOM_CMD = "adb shell \"settings put global settings_enable_monitor_phantom_procs false\""
    }

    /** 作ったときの「電池の最適化」の状態。戻ってきたときに変わっていたら作り直す */
    private var builtIgnoring: Boolean? = null

    private fun pad(c: LinearLayout) = c.apply { setPadding(act.dp(16), act.dp(2), act.dp(16), act.dp(2)) }

    override fun build(): View = page {
        val idleHere = !(ServerManager.runningProfileId == p.id && !ServerManager.isIdle)

        // サーバーの構成
        add(act.sectionLabel("ワールドと構成"))
        val wc = pad(act.card(4))
        wc.add(act.valueRow("今のワールド", "切り替える", "${p.name} ・ ${p.description}") { act.push(WorldsScreen(act)) })
        wc.add(act.divider())
        wc.add(act.valueRow("新規ワールドを作る", "作る") { act.push(PickTypeScreen(act, Draft())) })
        add(wc)

        // メモリ
        add(act.sectionLabel("メモリ"))
        val mc = act.card()
        val total = act.getSystemService(ActivityManager::class.java).let { am ->
            ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
        }
        val totalMb = (total / 1024 / 1024).toInt()
        val maxMb = maxOf(2048, ((totalMb - 3072) / 512) * 512)
        val cur = Settings.memoryMb(act).coerceIn(1024, maxMb)
        // 前の設定がこの端末には多すぎるとき（初期値 4GB など）は、上限に合わせて保存し直す
        if (Settings.memoryMb(act) != cur) Settings.setMemoryMb(act, cur)
        val label = act.text("", 16f, bold = true)
        fun showMem(v: Int) { label.text = "${"%.1f".format(v / 1024.0)} GB（この端末は約 ${"%.0f".format(totalMb / 1024.0)} GB）" }
        showMem(cur)
        mc.add(label)
        val seek = SeekBar(act).apply {
            max = (maxMb - 1024) / 512
            progress = (cur - 1024) / 512
            progressTintList = android.content.res.ColorStateList.valueOf(C.ACCENT)
            thumbTintList = android.content.res.ColorStateList.valueOf(C.ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) { showMem(1024 + v * 512) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { Settings.setMemoryMb(act, 1024 + (s?.progress ?: 0) * 512) }
            })
        }
        mc.add(seek, lp().margins(act, t = 8))
        mc.add(act.text(if (p.type.isBedrock) "次に起動したときから変わります。多すぎるとスマホ全体が重くなります。統合版（PowerNukkitX）は MOD を読まないぶん軽いので、数人なら 2〜3 GB から試してみてください。"
            else "次に起動したときから変わります。多すぎるとスマホ全体が重くなるので、MOD が少なければ 3〜4 GB で十分です。", 12f, C.TEXT3), lp().margins(act, t = 6))
        add(mc)

        if (p.type.isBedrock) {
            // 統合版（PowerNukkitX）の設定は pnx.yml。最初の起動で作られる
            add(act.sectionLabel("サーバーの設定（pnx.yml）"))
            val pc = pad(act.card(4))
            val yml = PnxConfig.file(act, p)
            if (!yml.isFile) {
                pc.add(act.text("一度サーバーを起動すると、設定のファイル（pnx.yml）ができて、ここから変えられます。", 13f, C.TEXT2).apply { setPadding(0, act.dp(12), 0, act.dp(12)) })
            } else {
                val d = PnxConfig.open(act, p)
                fun save(path: List<String>, raw: String) {
                    val doc = PnxConfig.open(act, p)
                    if (doc.set(path, raw)) { doc.save(); changed(); rebuild() } else act.toast("pnx.yml にこの項目が見つかりませんでした。「ファイルを直接編集」から変えてください")
                }
                // PowerNukkitX は数字で持つ（0 から順に）
                val diffs = listOf("ピースフル", "イージー", "ノーマル", "ハード")
                val modes = listOf("サバイバル", "クリエイティブ", "アドベンチャー", "スペクテイター")
                fun pick(list: List<String>, v: String?) = v?.toIntOrNull()?.let { list.getOrNull(it) } ?: (v ?: "既定")
                pc.add(act.valueRow("難易度", pick(diffs, d[PnxConfig.DIFFICULTY[0], PnxConfig.DIFFICULTY[1]] ?: "1")) {
                    act.choose("難易度", diffs) { i -> save(PnxConfig.DIFFICULTY, i.toString()) }
                })
                pc.add(act.divider())
                pc.add(act.valueRow("ゲームモード", pick(modes, d[PnxConfig.GAMEMODE[0], PnxConfig.GAMEMODE[1]] ?: "0"), "新しく入った人のゲームモード") {
                    act.choose("ゲームモード", modes) { i -> save(PnxConfig.GAMEMODE, i.toString()) }
                })
                pc.add(act.divider())
                val maxP = d[PnxConfig.MAX_PLAYERS[0], PnxConfig.MAX_PLAYERS[1]] ?: "20"
                pc.add(act.valueRow("最大人数", maxP) {
                    act.ask("最大人数", "人数", maxP, number = true) { v ->
                        val n = v.toIntOrNull()
                        if (n != null && n in 1..100) save(PnxConfig.MAX_PLAYERS, n.toString()) else act.toast("1〜100 で入れてください")
                    }
                })
                pc.add(act.divider())
                pc.add(act.switchRow("PvP", "プレイヤー同士で攻撃できる", (d[PnxConfig.PVP[0], PnxConfig.PVP[1]] ?: "true") == "true") { on ->
                    val doc = PnxConfig.open(act, p)
                    if (doc.set(PnxConfig.PVP, on.toString())) { doc.save(); changed() }
                })
                pc.add(act.divider())
                val motd = d[PnxConfig.MOTD[0], PnxConfig.MOTD[1]] ?: ""
                pc.add(act.valueRow("サーバーの名前", motd.ifEmpty { "PowerNukkitX Server" }, "統合版のサーバー一覧に出る名前") {
                    act.ask("サーバーの名前", "名前", motd) { v -> save(PnxConfig.MOTD, PnxConfig.quote(v)) }
                })
                pc.add(act.divider())
                pc.add(act.valueRow("ファイルを直接編集", "開く", "そのほかの設定（ポートなど）") { editProps() })
            }
            add(pc)
            add(act.text("ポートを 19132 から変えると、アプリに出るアドレスと合わなくなります。ゲームのデータ用の UDP ポート（udpPort）は、アプリが ${p.type.bedrockUdpPort} にそろえます。", 12f, C.TEXT3), lp().margins(act, t = 6))
        } else {
            // server.properties
            add(act.sectionLabel("サーバーの設定（server.properties）"))
            val props = ServerProps.of(act, p)
            val pc = pad(act.card(4))
            val diffs = listOf("peaceful" to "ピースフル", "easy" to "イージー", "normal" to "ノーマル", "hard" to "ハード")
            val modes = listOf("survival" to "サバイバル", "creative" to "クリエイティブ", "adventure" to "アドベンチャー", "spectator" to "スペクテイター")
            fun jp(list: List<Pair<String, String>>, v: String?) = list.firstOrNull { it.first == v }?.second ?: (v ?: "既定")
            pc.add(act.valueRow("難易度", jp(diffs, props["difficulty"] ?: "easy")) {
                act.choose("難易度", diffs.map { it.second }) { i -> props["difficulty"] = diffs[i].first; props.save(); changed(); rebuild() }
            })
            pc.add(act.divider())
            pc.add(act.valueRow("ゲームモード", jp(modes, props["gamemode"] ?: "survival")) {
                act.choose("ゲームモード", modes.map { it.second }) { i -> props["gamemode"] = modes[i].first; props.save(); changed(); rebuild() }
            })
            pc.add(act.divider())
            pc.add(act.valueRow("最大人数", props["max-players"] ?: "20") {
                act.ask("最大人数", "人数", props["max-players"] ?: "20", number = true) { v ->
                    val n = v.toIntOrNull()
                    if (n != null && n in 1..100) { props["max-players"] = n.toString(); props.save(); changed(); rebuild() }
                    else act.toast("1〜100 で入れてください")
                }
            })
            pc.add(act.divider())
            pc.add(act.switchRow("PvP", "プレイヤー同士で攻撃できる", (props["pvp"] ?: "true") == "true") { on ->
                props["pvp"] = on.toString(); props.save(); changed()
            })
            pc.add(act.divider())
            val motd = propUnescape(props["motd"] ?: "")
            pc.add(act.valueRow("サーバーの説明", motd.ifEmpty { "A Minecraft Server" }, "サーバー一覧に出る文") {
                act.ask("サーバーの説明", "説明", motd) { v ->
                    props["motd"] = propEscape(v.replace(Regex("[\\r\\n]"), " ")); props.save(); changed(); rebuild()
                }
            })
            pc.add(act.divider())
            pc.add(act.valueRow("ファイルを直接編集", "開く") { editProps() })
            add(pc)
        }
        if (!idleHere) add(act.text("変更は、サーバーを再起動すると反映されます。", 12f, C.TEXT3), lp().margins(act, t = 6))

        // 外部公開
        add(act.sectionLabel("外部公開（playit.gg）"))
        add(playitCard())

        // バックアップ
        add(act.sectionLabel("バックアップ"))
        val bc = pad(act.card(4))
        bc.add(act.switchRow("毎日 4時に自動でバックアップ", "サーバーが動いているときだけ", Settings.autoBackup(act)) { Settings.setAutoBackup(act, it) })
        bc.add(act.divider())
        bc.add(act.valueRow("残す数", "${Settings.keepBackups(act)}個", "古いものから消します") {
            val opts = listOf(3, 5, 10, 20)
            act.choose("残す数", opts.map { "${it}個" }) { i -> Settings.setKeepBackups(act, opts[i]); rebuild() }
        })
        bc.add(act.divider())
        val items = Backup.list(act, p)
        bc.add(act.valueRow("今すぐバックアップ", "作る", items.firstOrNull()?.let { "前回: ${formatDate(it.time)}（${formatBytes(it.size)}）" } ?: "まだありません") {
            ServerService.send(act, ServerService.ACTION_BACKUP, p.id)
            act.toast("バックアップを始めました。終わると通知が出ます")
        })
        bc.add(act.divider())
        bc.add(act.valueRow("バックアップから戻す", "選ぶ", "サーバーを止めているときだけ") { restore(items) })
        bc.add(act.divider())
        bc.add(act.valueRow("バックアップを書き出す", "選ぶ", "ダウンロードなど、アプリの外に保存します。アプリを消すとアプリの中のバックアップも消えます") { pickExport(items) })
        bc.add(act.divider())
        bc.add(act.valueRow("ほかの場所から取り込む", "選ぶ", "前のアプリのバックアップや、ワールドの zip") { pickImport() })
        add(bc)

        // 端末
        add(act.sectionLabel("端末"))
        val dc = pad(act.card(4))
        val pm = act.getSystemService(PowerManager::class.java)
        val ignoring = pm.isIgnoringBatteryOptimizations(act.packageName)
        builtIgnoring = ignoring
        dc.add(act.valueRow("電池の最適化", if (ignoring) "外しています" else "外す", "外すと、画面を消してもサーバーが止まりにくくなります") {
            if (!ignoring) {
                try {
                    act.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${act.packageName}")))
                } catch (e: Exception) {
                    // この画面が無い端末では、一覧の画面を開く
                    try {
                        act.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (e2: Exception) {
                        act.toast("設定の画面を開けませんでした。端末の設定の「電池」から外してください")
                    }
                }
            }
        })
        dc.add(act.divider())
        dc.add(act.valueRow("熱くなったら知らせる", "${Settings.tempWarn(act)}℃") {
            val opts = listOf(40, 43, 45, 48)
            act.choose("知らせる温度", opts.map { "${it}℃" }) { i -> Settings.setTempWarn(act, opts[i]); rebuild() }
        })
        dc.add(act.divider())
        dc.add(act.valueRow("電池が減ったら知らせる", "${Settings.battWarn(act)}%") {
            val opts = listOf(10, 15, 20, 30)
            act.choose("知らせる残り", opts.map { "${it}%" }) { i -> Settings.setBattWarn(act, opts[i]); rebuild() }
        })
        dc.add(act.divider())
        dc.add(act.switchRow("充電中だけ起動できるようにする", null, Settings.chargingOnly(act)) { Settings.setChargingOnly(act, it) })
        add(dc)

        Stability.addStabilitySettings(act, this)

        // 困ったとき
        add(act.sectionLabel("困ったとき"))
        val hc = pad(act.card(4))
        hc.add(act.valueRow("ログを保存", "保存", "うまく動かないときに送ってください") {
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, "pocketcube-log.txt")
            }
            try { act.startActivityForResult(i, REQ_LOG) } catch (e: Exception) { act.toast("保存の画面を開けませんでした") }
        })
        hc.add(act.divider())
        if (p.type.isBedrock) {
            // PowerNukkitX はクラッシュレポートを作らず、logs/server.log に書く
            hc.add(act.valueRow("サーバーのログ", "見る", "置き場所: profiles/${p.id}/server/logs/server.log") { Crash.open(act, p, null) })
        } else hc.add(act.valueRow("クラッシュレポート", "見る", "置き場所: profiles/${p.id}/server/crash-reports/") {
            val list = Crash.reports(act, p)
            if (list.isEmpty()) { act.toast("まだクラッシュレポートはありません"); return@valueRow }
            act.choose("クラッシュレポート", list.map { "${formatDate(it.lastModified())}  ${it.name}" }) { i -> act.push(CrashReportScreen(act, p, list[i])) }
        })
        hc.add(act.divider())
        hc.add(act.valueRow("サーバーが勝手に止まるとき", "見る") { phantomHelp() })
        add(hc)

        // このアプリについて
        add(act.sectionLabel("このアプリについて"))
        val ac = pad(act.card(4))
        val ver = try { act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        val head = act.vbox().apply { setPadding(0, act.dp(12), 0, act.dp(8)) }
        head.add(act.text("PocketCube Server  $ver".trim(), 15f, bold = true))
        head.add(act.text("made by しろのAIあそびば", 13f, C.TEXT2), lp().margins(act, t = 2))
        val javas = JavaRunner(act.filesDir, act.cacheDir) {}.installedMajors()
        head.add(act.text("入っている Java: ${if (javas.isEmpty()) "なし" else javas.joinToString("・")}", 13f, C.TEXT3), lp().margins(act, t = 6))
        head.add(act.text("Minecraft公式の製品ではありません。Mojang・Microsoftとは関係ありません。", 12f, C.TEXT2), lp().margins(act, t = 10))
        head.add(act.text("NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.", 11f, C.TEXT3), lp().margins(act, t = 4))
        head.add(act.text("サーバー本体・Java・playit は、それぞれの公式や公開の配布元からダウンロードします。どれもそれぞれのライセンスに従います。", 12f, C.TEXT3), lp().margins(act, t = 8))
        ac.add(head)
        ac.add(act.divider())
        ac.add(act.valueRow("Minecraft の利用規約（EULA）", "開く") { act.openUrl("https://aka.ms/MinecraftEULA") })
        ac.add(act.divider())
        ac.add(act.valueRow("PowerNukkitX（統合版のサーバー）", "開く", "LGPL v3。このアプリとは別のプロジェクトです") { act.openUrl(Catalog.PNX_SITE_URL) })
        ac.add(act.divider())
        ac.add(act.valueRow("オープンソースライセンス", "見る") { licenses() })
        add(ac)
    }

    private fun changed() {
        if (ServerManager.runningProfileId == p.id && ServerManager.isLive) act.toast("再起動すると反映されます")
    }

    private fun editProps() {
        val f = File(Profiles.serverDir(act, p), p.type.configFile)
        val e = EditText(act).apply {
            setText(if (f.isFile) f.readText() else "")
            setTextColor(C.TEXT)
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = Gravity.TOP
            minLines = 12
            background = roundRect(C.SURFACE2, 10f, act, C.LINE)
            setPadding(act.dp(10), act.dp(10), act.dp(10), act.dp(10))
        }
        val box = act.vbox(16, 8).apply { add(e) }
        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(p.type.configFile)
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                f.parentFile?.mkdirs(); f.writeText(e.text.toString()); changed(); rebuild()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    /** このワールドのサーバーが止まっていて、準備中でもないか */
    private fun stoppedHere(): Boolean =
        (ServerManager.isIdle || ServerManager.runningProfileId != p.id) &&
            !(ServerManager.autoRestartAt != 0L && ServerManager.runningProfileId == p.id) &&
            !(Installer.progress.running && Installer.progress.profileId == p.id)

    private fun restore(items: List<Backup.Item>) {
        if (!stoppedHere()) { act.toast("サーバーを止めてから戻してください"); return }
        if (items.isEmpty()) { act.toast("バックアップがまだありません"); return }
        act.choose("どのバックアップに戻しますか？", items.map { "${formatDate(it.time)}（${formatBytes(it.size)}）" }) { i ->
            val item = items[i]
            act.confirm("この時点に戻しますか？", "今のワールドは、戻す前にバックアップを作ってから置き換えます。", "戻す", danger = true) {
                act.toast("戻しています…")
                bg({
                    // 今の状態を残してから戻す（選んだ zip は古いものとして消されないようになっている）
                    Backup.restoreSafely(act, p, item) { ServerManager.log(it) }
                }) { r ->
                    act.toast(if (r.isSuccess) "戻しました" else "戻せませんでした: ${r.exceptionOrNull()?.message}")
                    rebuild()
                }
            }
        }
    }

    // ---- バックアップをアプリの外に書き出す ----

    /** 書き出すバックアップ（ファイルの保存先を選ぶ画面から戻るまで覚えておく） */
    private var exporting: Backup.Item? = null

    private fun pickExport(items: List<Backup.Item>) {
        if (items.isEmpty()) { act.toast("バックアップがまだありません。先に「今すぐバックアップ」で作ってください"); return }
        act.choose("どのバックアップを書き出しますか？", items.map { "${formatDate(it.time)}（${formatBytes(it.size)}）" }) { i ->
            val item = items[i]
            exporting = item
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE, "pocketcube-${p.name}-${item.file.name}".replace(Regex("[\\\\/:*?\"<>|]"), "_"))
            }
            try { act.startActivityForResult(intent, REQ_EXPORT) } catch (e: Exception) { act.toast("保存の画面を開けませんでした") }
        }
    }

    private fun exportTo(uri: Uri) {
        val item = exporting ?: return
        exporting = null
        act.toast("書き出しています…")
        bg({
            act.contentResolver.openOutputStream(uri)?.use { out -> item.file.inputStream().use { it.copyTo(out) } }
                ?: throw IllegalStateException("書き込めませんでした")
        }) { r -> act.toast(if (r.isSuccess) "書き出しました。新しい端末やアプリでは「ほかの場所から取り込む」で戻せます" else "書き出せませんでした: ${r.exceptionOrNull()?.message}") }
    }

    private fun licenses() {
        val msg = "このアプリ\nMIT License\n\n" +
            "Kotlin 標準ライブラリ\nApache License 2.0\n\n" +
            "XZ for Java\n0BSD（パブリックドメイン）\n\n" +
            "統合版の通信の部品（APK に同梱）\nlibdatachannel-java（MIT）、libdatachannel・libjuice（MPL-2.0）、usrsctp・libsrtp（BSD-3-Clause）、plog・nlohmann/json（MIT）、Mbed TLS（Apache-2.0）\n\n" +
            "OpenJDK（Termux のパッケージ、使うときにダウンロード）\nGPLv2 + Classpath Exception\n\n" +
            "playit agent（playit-cloud/playit-agent、使うときにダウンロード）\nBSD-2-Clause\n\n" +
            "PowerNukkitX（統合版のサーバー、使うときにダウンロード）\nLGPL-3.0\n\n" +
            "Minecraft のサーバー本体・Forge・NeoForge・Fabric・Quilt・Paper も、アプリには入っていません。起動するときにそれぞれの配布元から取得し、それぞれのライセンスに従います。"
        val b = AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("オープンソースライセンス")
            .setMessage(msg)
            .setPositiveButton("閉じる", null)
        // 同梱の部品のライセンスの全文（scripts/collect-native-licenses.sh が assets/licenses に入れる）
        val files = try { act.assets.list("licenses")?.toList().orEmpty() } catch (e: Exception) { emptyList() }
        if (files.isNotEmpty()) b.setNeutralButton("全文を見る") { _, _ -> licenseTexts(files) }
        b.show()
    }

    private fun licenseTexts(files: List<String>) {
        val text = files.sorted().joinToString("\n\n") { name ->
            val body = try { act.assets.open("licenses/$name").use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { "（読めませんでした）" }
            "==== ${name.removeSuffix(".txt")} ====\n\n$body"
        }
        val tv = act.mono(text, 10.5f).apply { setTextIsSelectable(true); setPadding(act.dp(16), act.dp(8), act.dp(16), act.dp(8)) }
        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("ライセンスの全文")
            .setView(ScrollView(act).apply { addView(tv) })
            .setPositiveButton("閉じる", null)
            .show()
    }

    // ---- ほかの場所から取り込む ----

    private fun pickImport() {
        if (!stoppedHere()) { act.toast("サーバーを止めてから取り込んでください"); return }
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        try { act.startActivityForResult(i, REQ_IMPORT) } catch (e: Exception) { act.toast("ファイルを選ぶ画面を開けませんでした") }
    }

    private fun confirmImport(uri: Uri) {
        if (!stoppedHere()) { act.toast("サーバーを止めてから取り込んでください"); return }
        act.confirm(
            "このワールドに取り込みますか？",
            "「${p.name}」の今のワールドを、選んだ zip の中身に置き換えます。置き換える前に、今の状態のバックアップを作ります。\n\n" +
                if (p.type.isBedrock) "統合版のワールドは、このアプリで作った統合版のワールドのバックアップ（worlds/ が入った zip）だけ取り込めます。"
                else "ワールドを作った Minecraft のバージョンが ${p.mc} より新しいと、開けないことがあります。",
            "取り込む", danger = true,
        ) {
            act.toast("取り込んでいます…")
            bg({ WorldImport.run(act, p, uri) { ServerManager.log(it) } }) { r ->
                act.toast(if (r.isSuccess) "取り込みました" else "取り込めませんでした: ${r.exceptionOrNull()?.message}")
                rebuild()
            }
        }
    }

    private fun phantomHelp() {
        val msg = "Android 12 以降は、アプリが動かしている別のプログラム（このアプリでは Java と playit）を、増えすぎると止めることがあります。" +
            "ログに「signal 9」が出て止まるときはこれが原因かもしれません。\n\n" +
            "Mac に adb（Android Studio に入っています）があれば、USB でつないで次の1行を実行すると、この仕組みを切れます（戻すときは false を true に）。端末の設定を変えるので、やるかどうかはご自身で決めてください。\n\n$PHANTOM_CMD" +
            if (Build.VERSION.SDK_INT >= 34) "\n\nAndroid 14 以降は、開発者向けオプションの「子プロセスの制限を無効にする」でも同じことができます。" else ""
        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("サーバーが勝手に止まるとき")
            .setMessage(msg)
            .setPositiveButton("コマンドをコピー") { _, _ -> act.copy("adb", PHANTOM_CMD) }
            .setNegativeButton("閉じる", null)
            .show()
    }

    private fun playitCard(): View {
        val c = act.card()
        val phase = PlayitManager.phase(act)
        c.add(act.text(phase.label, 16f, bold = true))
        fun line(s: String) = c.add(act.text(s, 13f, C.TEXT2), lp().margins(act, t = 6))
        fun btn(s: String, style: BtnStyle = BtnStyle.PRIMARY, f: () -> Unit) = c.add(act.button(s, style, f), lp().margins(act, t = 10))
        when (phase) {
            PlayitManager.Phase.NOT_INSTALLED -> {
                line("playit.gg を使うと、ルーターの設定なしで外から入れるようになります。まず playit のプログラム（数MB）をダウンロードします。")
                btn("準備する（ダウンロード）") { Thread { PlayitManager.install(act.applicationContext) }.start(); rebuild() }
            }
            PlayitManager.Phase.INSTALLING -> line("ダウンロードしています…")
            PlayitManager.Phase.NOT_LINKED -> {
                line("次に playit.gg のアカウントと連携します。ボタンを押すとブラウザで playit.gg のページが開くので、ご自身でログインして承認してください。")
                btn("アカウントと連携する") {
                    val code = PlayitManager.newClaimCode()
                    val ctx = act.applicationContext
                    Thread { PlayitManager.waitForClaim(ctx, code) }.start()
                    act.openUrl(PlayitManager.claimUrl(code))
                }
            }
            PlayitManager.Phase.LINKING -> {
                line("ブラウザで承認されるのを待っています（10分まで）。")
                PlayitManager.pendingClaimCode?.let { code -> btn("ページをもう一度開く", BtnStyle.SECONDARY) { act.openUrl(PlayitManager.claimUrl(code)) } }
                btn("連携をやめる", BtnStyle.TEXT) { PlayitManager.cancelClaim() }
            }
            PlayitManager.Phase.READY, PlayitManager.Phase.RUNNING -> {
                val pub = PlayitManager.publicAddress(p.type.isBedrock)
                if (pub != null) {
                    val row = act.hbox()
                    row.addView(act.text(pub, 16f, bold = true).apply { setTextIsSelectable(true) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(act.button("コピー", BtnStyle.TEXT) { act.copy("address", pub) })
                    c.add(row, lp().margins(act, t = 6))
                } else if (phase == PlayitManager.Phase.RUNNING) {
                    line(PlayitManager.addressText.ifEmpty { "アドレスを確認しています…" })
                }
                c.add(act.switchRow("サーバーの起動と一緒に公開する", null, PlayitManager.autoStart(act)) { PlayitManager.setAutoStart(act, it) })
                if (phase == PlayitManager.Phase.RUNNING) btn("公開を止める", BtnStyle.SECONDARY) { PlayitManager.stop(); rebuild() }
                else btn("今すぐ公開を始める", BtnStyle.SECONDARY) { PlayitManager.start(act.applicationContext); rebuild() }
                if (p.type.isBedrock) {
                    // 統合版 26.60 からは NetherNet: 手続きは TCP、ゲームのデータは UDP。トンネルが2本いる
                    if (phase == PlayitManager.Phase.RUNNING) {
                        val udp = PlayitManager.bedrockUdpTunnel(act)
                        line("TCP（友だちが入れるアドレス）: ${pub ?: "まだありません"}")
                        line("UDP（ゲームのデータ用）: ${udp?.address ?: "まだありません"}")
                    }
                    line("統合版（26.60 以降）は NetherNet という方式でつながるので、playit.gg のページの「Add Tunnel」でトンネルを2本作ります。")
                    line("1. 種類「TCP」、ローカルのポート 19132。友だちが「サーバーを追加」に入れるのは、このトンネルのアドレスです。")
                    line("2. 種類「UDP」、ローカルのポート ${p.type.bedrockUdpPort}。ゲームのデータが通ります。このアドレスは、起動のときにアプリが pnx.yml に書き込みます。")
                    line("種類「Minecraft Bedrock」のトンネルは前の方式（RakNet）用なので、今の統合版では使えません。トンネルを作ったり変えたりしたら、サーバーを再起動してください。")
                } else line("アドレスが出ないときは、playit.gg のページで「Add Tunnel」→「Minecraft Java」を選び、ローカルのポートを 25565 にしてトンネルを作ってください。")
                line(if (p.type.isBedrock) "外に公開するときは、プレイヤーのタブで許可リストをオンにするのがおすすめです。" else "外に公開するときは、プレイヤーのタブでホワイトリストをオンにするのがおすすめです。")
                btn("連携を解除", BtnStyle.DANGER) {
                    act.confirm("連携を解除しますか？", "この端末に保存した鍵を消します。playit.gg のページに残ったエージェントは、そちらで削除できます。", "解除する", danger = true) {
                        PlayitManager.forget(act.applicationContext); rebuild()
                    }
                }
            }
        }
        return c
    }

    override fun onShow() {
        PlayitManager.addListener(playitListener)
        // 電池の最適化の画面から戻ってきたときに、表示を新しくする
        val now = act.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(act.packageName)
        if (builtIgnoring != null && builtIgnoring != now) rebuild()
    }
    override fun onHide() { PlayitManager.removeListener(playitListener) }
    private val playitListener: () -> Unit = { act.runOnUiThread { rebuild() } }
    override fun onChange() {}

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != android.app.Activity.RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_LOG -> saveLog(uri)
            REQ_IMPORT -> confirmImport(uri)
            REQ_EXPORT -> exportTo(uri)
        }
    }

    private fun saveLog(uri: Uri) {
        val ver = try { act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        bg({
            act.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { w ->
                w.write("PocketCube Server $ver ログ\n")
                w.write("端末: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
                w.write("ワールド: ${p.name} / ${p.description} / Java ${p.java}\n\n")
                for (l in ServerManager.allLines()) w.write("${l.time} ${l.text}\n")
            } ?: throw IllegalStateException("書き込めませんでした")
        }) { r -> act.toast(if (r.isSuccess) "保存しました" else "保存できませんでした") }
    }
}

// ---- server.properties の文字 ----

/**
 * server.properties は Java の Properties 形式で、古いバージョンは ISO-8859-1 で読む。
 * 日本語が化けないよう、ASCII 以外は \\uXXXX にして書く。
 */
private fun propEscape(v: String): String = buildString {
    for (c in v) when {
        c == '\\' -> append("\\\\")
        c.code < 0x20 || c.code > 0x7e -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
}

private fun propUnescape(v: String): String {
    val sb = StringBuilder()
    var i = 0
    while (i < v.length) {
        val c = v[i]
        if (c == '\\' && i + 1 < v.length) {
            val n = v[i + 1]
            if (n == 'u' && i + 6 <= v.length) {
                val code = v.substring(i + 2, i + 6).toIntOrNull(16)
                if (code != null) { sb.append(code.toChar()); i += 6; continue }
            }
            sb.append(when (n) { 't' -> '\t'; 'n' -> '\n'; 'r' -> '\r'; else -> n })
            i += 2
            continue
        }
        sb.append(c); i++
    }
    return sb.toString()
}

// ---- バックアップやワールドの zip を取り込む ----

/**
 * 外から選んだ zip を、今のワールドとして取り込む。
 * - このアプリのバックアップ（world/…, world_nether/…, world_the_end/…）
 * - ワールドのフォルダをそのまま zip にしたもの（中のどこかに level.dat がある）
 * のどちらも受け付ける。zip の外に書き出すような名前（../ など）は無視する。
 */
object WorldImport {

    fun run(ctx: Context, p: Profile, uri: Uri, log: (String) -> Unit) {
        val tmp = File(ctx.cacheDir, "import-${System.currentTimeMillis()}.zip")
        val sd = Profiles.serverDir(ctx, p).canonicalFile
        val staging = File(sd, ".import-tmp")
        try {
            // 2回読むので、いったんアプリの中にコピーする
            ctx.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalStateException("ファイルを読めませんでした")
            val zip = openZip(tmp)
            zip.use { z ->
                val names = z.entries().asSequence().map { it.name.replace('\\', '/') }.toList()
                val plan = if (p.type.isBedrock) planBedrock(names) else plan(names, Backup.levelName(ctx, p))
                // 空き容量の確認（書いてある大きさの合計 + 少し余裕）
                val need = z.entries().asSequence().filter { plan.target(it.name.replace('\\', '/')) != null }.sumOf { maxOf(it.size, 0L) }
                if (need > 0 && sd.usableSpace < need + 200_000_000L) throw IllegalStateException("空き容量が足りません（約${formatBytes(need)}必要）")

                // 先に今の状態をバックアップ
                if (Backup.worldDirs(ctx, p).isNotEmpty()) Backup.create(ctx, p, log)

                staging.deleteRecursively()
                staging.mkdirs()
                val stagingPath = staging.canonicalPath + File.separator
                var count = 0
                for (e in z.entries()) {
                    val rel = plan.target(e.name.replace('\\', '/')) ?: continue
                    val f = File(staging, rel).canonicalFile
                    if (!f.path.startsWith(stagingPath)) continue // フォルダの外には書かない
                    if (e.isDirectory) { f.mkdirs(); continue }
                    f.parentFile?.mkdirs()
                    z.getInputStream(e).use { input -> f.outputStream().use { input.copyTo(it) } }
                    count++
                }
                val ok = if (p.type.isBedrock) File(staging, "worlds").listFiles()?.any { File(it, "level.dat").isFile } == true
                    else File(staging, plan.level + "/level.dat").isFile
                if (!ok) throw IllegalStateException("level.dat を取り出せませんでした")

                // ここまでうまくいったら入れ替える
                Backup.worldDirs(ctx, p).forEach { it.deleteRecursively() }
                for (d in staging.listFiles() ?: emptyArray()) {
                    val dest = File(sd, d.name)
                    dest.deleteRecursively()
                    if (!d.renameTo(dest)) {
                        d.copyRecursively(dest, overwrite = true)
                    }
                }
                log("zip からワールドを取り込みました（${count}個のファイル）")
            }
        } finally {
            tmp.delete()
            staging.deleteRecursively()
        }
    }

    /** zip の中のどこを、どのフォルダに入れるか */
    class Plan(val level: String, private val map: List<Pair<String, String>>) {
        fun target(name: String): String? {
            if (name.startsWith("__MACOSX/") || name.endsWith("/session.lock") || name == "session.lock") return null
            for ((from, to) in map) {
                if (name.startsWith(from)) {
                    val rest = name.removePrefix(from)
                    if (rest.isEmpty()) return null
                    return "$to/$rest"
                }
            }
            return null
        }
    }

    /**
     * 統合版（PowerNukkitX）: このアプリの統合版のバックアップ（worlds/<名前>/level.dat …）だけ受け付ける。
     * 統合版の本体で書き出した .mcworld などは、PowerNukkitX で開けるか確かめていないので、まだ受け付けない。
     */
    fun planBedrock(names: List<String>): Plan {
        val ok = names.any { Regex("^worlds/[^/]+/level\\.dat$").matches(it) }
        if (!ok) {
            if (names.any { it.endsWith("level.dat") } && names.any { it.contains("region/") })
                throw IllegalStateException("Java版のワールドのようです。統合版のワールドには取り込めません")
            throw IllegalStateException("このアプリで作った統合版のワールドのバックアップ（worlds/ が入った zip）を選んでください")
        }
        return Plan("worlds", listOf("worlds/" to "worlds"))
    }

    fun plan(names: List<String>, level: String): Plan {
        val levelDats = names.filter { (it == "level.dat" || it.endsWith("/level.dat")) && !it.startsWith("__MACOSX/") }
        if (levelDats.isEmpty()) throw IllegalStateException("zip の中にワールド（level.dat）がありません")
        // いちばん浅いところの level.dat をワールドとみなす
        val main = levelDats.minByOrNull { it.count { c -> c == '/' } }!!
        val prefix = main.removeSuffix("level.dat") // "" か "なにか/"
        if (names.any { it.startsWith(prefix + "db/") } && names.none { it.startsWith(prefix + "region/") }) {
            throw IllegalStateException("統合版のワールドのようです。Java版のワールドを選んでください")
        }
        val map = mutableListOf<Pair<String, String>>()
        if (prefix.isNotEmpty()) {
            // Paper などのネザーとエンド（world_nether / world_the_end）も一緒に
            val dirName = prefix.removeSuffix("/").substringAfterLast('/')
            val parent = prefix.removeSuffix("/").substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            map += parent + dirName + "_nether/" to level + "_nether"
            map += parent + dirName + "_the_end/" to level + "_the_end"
        }
        map += prefix to level
        return Plan(level, map)
    }

    /** 日本語の Windows で作った zip（Shift_JIS の名前）も開けるようにする */
    private fun openZip(f: File): ZipFile {
        for (cs in listOf(Charsets.UTF_8, java.nio.charset.Charset.forName("MS932"))) {
            var z: ZipFile? = null
            try {
                z = ZipFile(f, cs)
                z.entries().asSequence().forEach { it.name } // 名前を全部読めるか確かめる
                return z
            } catch (e: Exception) {
                try { z?.close() } catch (_: Exception) {}
            }
        }
        throw IllegalStateException("zip ファイルとして開けませんでした")
    }
}
