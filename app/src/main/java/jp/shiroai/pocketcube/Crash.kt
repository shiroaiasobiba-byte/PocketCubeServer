package jp.shiroai.pocketcube

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.view.View
import android.widget.LinearLayout
import java.io.File
import java.io.RandomAccessFile

/**
 * サーバーが落ちたときのクラッシュレポート。
 * 置き場所: profiles/<ID>/server/crash-reports/（Minecraft・Forge・Fabric などが書く）
 * Java 自体が落ちたときは server/hs_err_pid*.log ができる。
 */
object Crash {

    /** 落ちたときの記録。画面でまだ聞いていないものを pending に入れておく */
    data class Down(val profileId: String, val time: Long, val code: Int, val report: File?, val willRestart: Boolean, val reason: Reason? = null)

    /** ログから分かった止まった理由。modProblem なら MOD を直さないとまた同じところで止まる */
    data class Reason(val summary: String, val details: List<String>, val modProblem: Boolean)

    private val fabricLine = Regex("Mod '(.+?)' \\((.+?)\\) (\\S+) requires (.+?) of '(.+?)' \\((.+?)\\), (?:but only the wrong version is present: (\\S+?)!|which is missing!)")

    /** 今回の起動のログ（アプリが受け取った分）から、よくある止まり方を探す */
    fun explain(lines: List<String>, p: Profile? = null): Reason? {
        val all = lines.joinToString("\n")
        when {
            all.contains("Incompatible mods found") || all.contains("Incompatible mod set") || all.contains("are incompatible with the game or each other") -> {
                val d = fabricLine.findAll(all).map { m ->
                    val mod = m.groupValues[1]; val dep = m.groupValues[5]; val need = m.groupValues[4].removePrefix("any version").removePrefix("version ").trim(); val present = m.groupValues[7]
                    if (present.isNotEmpty()) "「$mod」は $dep ${need.ifEmpty { "の別のバージョン" }} 用です（今は $present）"
                    else "「$mod」には $dep が必要ですが、入っていません"
                }.distinct().take(6).toList()
                val details = d.ifEmpty { lines.filter { it.trim().startsWith("- ") }.map { it.trim() }.distinct().take(6) }
                return Reason("MOD がこのワールドの Minecraft のバージョンや、ほかの MOD と合わないため、Fabric が起動を止めました。", details, true)
            }
            all.contains("Missing or unsupported mandatory dependencies") || all.contains("Mod Loading has failed") || all.contains("ModLoadingException") -> {
                val details = lines.map { it.trim() }.filter {
                    it.startsWith("Mod ID:") || it.contains("Requested by:") || it.contains("Expected range:") || it.contains("Actual version:") || it.contains("requires")
                }.distinct().take(8)
                return Reason("MOD の前提 MOD が足りないか、バージョンが合わないため、起動できませんでした。", details, true)
            }
            all.contains("UnsupportedClassVersionError") ->
                return Reason("${p?.type?.addonWord ?: "MOD"}かサーバーが、今の Java より新しい Java を必要としています。", emptyList(), true)
            all.contains("FAILED TO BIND TO PORT") || all.contains("Address already in use") ->
                return Reason("ポート ${p?.type?.defaultPort ?: ServerManager.PORT} がほかのアプリで使われています。ほかのサーバーアプリを止めてから起動してください。", emptyList(), false)
            p?.type?.isBedrock == true && all.contains("UnsatisfiedLinkError") ->
                return Reason("統合版の通信部品（libdatachannel）を読み込めませんでした。アプリを最新のビルドに入れ直してください。", emptyList(), false)
            all.contains("OutOfMemoryError") ->
                return Reason(if (p?.type?.isBedrock == true) "メモリが足りなくなりました。設定でメモリ上限を上げるか、プラグインを減らしてください。" else "メモリが足りなくなりました。設定でメモリ上限を変えるか、MOD を減らしてください。", emptyList(), false)
        }
        return null
    }

    @Volatile var pending: Down? = null

    const val EXTRA_OPEN = "open_crash"
    private const val ID_DOWN = 7

    fun reportsDir(ctx: Context, p: Profile) = File(Profiles.serverDir(ctx, p), "crash-reports")
    /** 統合版（PowerNukkitX）は logs/server.log に書く */
    fun latestLog(ctx: Context, p: Profile) = File(Profiles.serverDir(ctx, p), if (p.type.isBedrock) "logs/server.log" else "logs/latest.log")

    /** クラッシュレポート（新しい順） */
    fun reports(ctx: Context, p: Profile): List<File> {
        val a = reportsDir(ctx, p).listFiles { f -> f.isFile && f.name.endsWith(".txt") }?.toList() ?: emptyList()
        val b = Profiles.serverDir(ctx, p).listFiles { f -> f.isFile && f.name.startsWith("hs_err_pid") }?.toList() ?: emptyList()
        return (a + b).sortedByDescending { it.lastModified() }
    }

    /** この起動のあとにできたレポート */
    fun newestSince(ctx: Context, p: Profile, since: Long): File? =
        reports(ctx, p).firstOrNull { it.lastModified() >= since }

    /** 落ちたことを記録して、通知を出す（サービスから呼ぶ） */
    fun reportDown(ctx: Context, p: Profile, code: Int, report: File?, willRestart: Boolean, reason: Reason? = null) {
        val d = Down(p.id, System.currentTimeMillis(), code, report, willRestart, reason)
        pending = d
        ServerManager.event("サーバーがダウン（コード $code）")
        ServerManager.log(
            if (report != null) "サーバーがダウンしました。クラッシュレポート: ${report.path}"
            else "サーバーがダウンしました。クラッシュレポートは出ていません（ログ: ${latestLog(ctx, p).path}）"
        )
        val open = PendingIntent.getActivity(
            ctx, 20,
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_OPEN, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = buildString {
            append("「${p.name}」が止まりました（終了コード $code）。")
            reason?.let { append(it.summary) }
            if (willRestart) append("10秒後に自動で再起動します。")
            append(if (report != null) "クラッシュレポートを開けます。" else "ログを開けます。")
        }
        val icon = Icon.createWithResource(ctx, R.drawable.ic_stat_cube)
        val n = Notification.Builder(ctx, "warn")
            .setSmallIcon(R.drawable.ic_stat_cube)
            .setContentTitle("サーバーがダウンしました")
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(icon, if (report != null) "レポートを開く" else "ログを開く", open).build())
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID_DOWN, n)
        ServerManager.notifyChanged()
    }

    fun cancelNotification(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).cancel(ID_DOWN)

    /** 画面で「開きますか？」を聞く。まだ聞いていないダウンがあれば1回だけ */
    fun askIfPending(act: MainActivity) {
        val d = synchronized(this) { pending?.also { pending = null } } ?: return
        cancelNotification(act)
        val p = Profiles.get(act, d.profileId) ?: return
        val r = d.reason
        if (r != null) {
            // 理由が分かったときは、やさしく説明して、直す場所（MOD タブ）へ案内する
            val msg = buildString {
                append("「${p.name}」が止まりました（終了コード ${d.code}）。\n\n")
                append(r.summary)
                if (r.details.isNotEmpty()) append("\n\n" + r.details.joinToString("\n"))
                if (r.modProblem) append("\n\n${p.type.addonWord}タブで、その${p.type.addonWord}をオフにするか、合う版に入れ替えてください。")
                if (d.willRestart) append("\n\n10秒後に自動で再起動します。")
            }
            val b = android.app.AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("サーバーがダウンしました").setMessage(msg)
                .setNeutralButton(if (d.report != null) "レポート" else "ログ") { _, _ -> open(act, p, d.report) }
                .setNegativeButton("閉じる", null)
            if (r.modProblem && p.type.addonDir != null) b.setPositiveButton("${p.type.addonWord}タブへ") { _, _ ->
                Profiles.setCurrent(act, p); MainScreen.tabIndex = 3; act.reset(MainScreen(act))
            }
            b.show()
            return
        }
        val msg = buildString {
            append("「${p.name}」が止まりました（終了コード ${d.code}）。")
            if (d.willRestart) append("\n10秒後に自動で再起動します。")
            append("\n\n")
            append(if (d.report != null) "クラッシュレポートを開きますか？" else "クラッシュレポートは出ていません。ログを開きますか？")
        }
        act.confirm("サーバーがダウンしました", msg, "開く") { open(act, p, d.report) }
    }

    /** 通知から来たとき: 聞かずにそのまま開く */
    fun openFromNotification(act: MainActivity) {
        val d = synchronized(this) { pending?.also { pending = null } }
        cancelNotification(act)
        val p = Profiles.get(act, d?.profileId) ?: Profiles.current(act) ?: return
        open(act, p, d?.report ?: reports(act, p).firstOrNull())
    }

    fun open(act: MainActivity, p: Profile, f: File?) {
        val file = f ?: latestLog(act, p).takeIf { it.exists() }
        if (file == null) { act.toast("開けるレポートもログもありません"); return }
        act.push(CrashReportScreen(act, p, file))
    }

    /** 大きすぎるファイルは後ろのほうだけ読む */
    fun readTail(f: File, max: Int = 200_000): String {
        RandomAccessFile(f, "r").use { r ->
            val len = r.length()
            val start = maxOf(0L, len - max)
            r.seek(start)
            val buf = ByteArray((len - start).toInt())
            r.readFully(buf)
            val s = String(buf, Charsets.UTF_8)
            return if (start > 0) "（長いので後ろの部分だけ出しています）\n" + s.substringAfter('\n') else s
        }
    }

    /** MOD の競合などの手がかりになりそうな行 */
    fun hints(text: String): List<String> {
        val lines = text.lines()
        val out = ArrayList<String>()
        for ((i, l) in lines.withIndex()) {
            val t = l.trim()
            when {
                t.startsWith("Description:") -> out += t
                t.startsWith("Suspected Mod") -> {
                    out += t
                    lines.drop(i + 1).take(4).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("Stacktrace") }.forEach { out += it }
                }
                t.startsWith("Caused by:") && out.none { it.startsWith("Caused by:") } -> out += t
                t.contains("is missing") || t.contains("requires") && t.contains("mod") -> if (out.size < 12) out += t
            }
            if (out.size >= 12) break
        }
        return out.distinct()
    }
}

/** クラッシュレポート（やログ）を読む画面 */
class CrashReportScreen(act: MainActivity, private val p: Profile, private val file: File) : Screen(act) {
    private var text: String? = null
    private var error: String? = null

    override fun build(): View {
        val bottom = act.hbox().apply {
            addView(act.button("コピー", BtnStyle.SECONDARY) {
                text?.let { act.copy("crash", it) }
            }, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(act, r = 8))
            addView(act.button("ほかのレポート", BtnStyle.SECONDARY) {
                val list = Crash.reports(act, p)
                if (list.isEmpty()) { act.toast("ほかのクラッシュレポートはありません"); return@button }
                act.choose("クラッシュレポート", list.map { "${formatDate(it.lastModified())}  ${it.name}" }) { i ->
                    act.replace(CrashReportScreen(act, p, list[i]))
                }
            }, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val isLog = !file.name.startsWith("crash-") && !file.name.startsWith("hs_err")
        return frame(if (isLog) "ログ" else "クラッシュレポート", "${file.name}（${formatDate(file.lastModified())}）", bottom = bottom) {
            add(act.text("保存場所: ${file.path}", 12f, C.TEXT3).apply { setTextIsSelectable(true) }, lp().margins(act, b = 12))
            val t = text
            when {
                error != null -> add(act.note(error!!, warn = true))
                t == null -> add(act.text("読み込んでいます…", 14f, C.TEXT2))
                else -> {
                    val h = Crash.hints(t)
                    if (h.isNotEmpty()) {
                        add(act.sectionLabel("手がかり"))
                        val c = act.card(12)
                        c.add(act.mono(h.joinToString("\n"), 11.5f).apply { setTextIsSelectable(true) })
                        add(c, lp().margins(act, b = 4))
                        add(act.text("${p.type.addonWord}の名前が出ていたら、その${p.type.addonWord}を外すか、版を合わせると直ることが多いです", 12f, C.TEXT2), lp().margins(act, b = 12))
                    }
                    add(act.sectionLabel("全文"))
                    val c = act.card(12)
                    c.add(act.mono(t, 10.5f).apply { setTextIsSelectable(true) })
                    add(c)
                }
            }
        }
    }

    override fun onShow() {
        if (text != null || error != null) return
        bg({ Crash.readTail(file) }) { r ->
            r.onSuccess { text = it }.onFailure { error = "読み込めませんでした: ${it.message}" }
            act.rebuild()
        }
    }
}
