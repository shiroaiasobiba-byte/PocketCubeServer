package jp.shiroai.pocketcube

import android.app.ActivityManager
import android.content.Context
import android.widget.LinearLayout

/**
 * 安定して動かすための設定と判定（自動の再起動、メモリの見張り、Android に止められたときの案内）。
 * 設定は自分専用の SharedPreferences に持つ。
 */
object Stability {

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("stability", Context.MODE_PRIVATE)

    /** 落ちたら自動で再起動する（初期はオン） */
    fun autoRestart(ctx: Context) = prefs(ctx).getBoolean("autoRestart", true)
    fun setAutoRestart(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("autoRestart", v).apply()

    /** 自動で再起動するまでの待ち時間 */
    const val RESTART_DELAY_MS = 10_000L
    /** この時間の中で */
    const val RESTART_WINDOW_MS = 10 * 60_000L
    /** この回数まで自動で再起動する */
    const val RESTART_MAX = 3

    // ---- メモリ ----

    fun memInfo(ctx: Context): ActivityManager.MemoryInfo =
        ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

    private fun gb(bytes: Long) = "%.1f".format(bytes / 1024.0 / 1024.0 / 1024.0)
    private fun gbMb(mb: Int) = "%.1f".format(mb / 1024.0)

    /**
     * 起動の前に、メモリ上限（-Xmx）が多すぎないか見る。大丈夫なら null、心配なら説明の文。
     * Java は上限のほかに 0.5〜1GB ほど使うので、空きより上限が大きいと落ちやすい。
     */
    fun preStartWarning(ctx: Context, memoryMb: Int = Settings.memoryMb(ctx)): String? {
        val mi = memInfo(ctx)
        val xmx = memoryMb.toLong() * 1024 * 1024
        return when {
            xmx > mi.totalMem * 6 / 10 ->
                "メモリ上限（${gbMb(memoryMb)} GB）が、この端末のメモリ（約 ${gb(mi.totalMem)} GB）に対して大きすぎます。" +
                    "スマホ全体が重くなったり、サーバーが止められたりしやすくなります。設定で上限を下げるのがおすすめです。"
            mi.lowMemory || xmx > mi.availMem ->
                "今の空きメモリは約 ${gb(mi.availMem)} GB で、メモリ上限（${gbMb(memoryMb)} GB）より少なめです。" +
                    "ほかのアプリを閉じるか、設定で上限を下げると安定します。"
            else -> null
        }
    }

    /** 動いている間、端末のメモリが足りなくなっているか */
    fun systemLow(ctx: Context): Boolean {
        val mi = memInfo(ctx)
        return mi.lowMemory || mi.availMem < maxOf(mi.threshold * 3 / 2, 400L * 1024 * 1024)
    }

    /** サーバーの使用量（RSS）がメモリ上限に近いか */
    fun nearLimit(rssMb: Int?, memoryMb: Int): Boolean = rssMb != null && rssMb >= memoryMb

    const val LOW_MEMORY_TITLE = "スマホのメモリが足りなくなっています"
    const val LOW_MEMORY_BODY = "このままだとサーバーが止められることがあります。ほかのアプリを閉じるか、設定でメモリ上限を下げてください。"
    const val NEAR_LIMIT_TITLE = "サーバーのメモリが上限に近づいています"
    const val NEAR_LIMIT_BODY = "重くなったり落ちたりするときは、設定でメモリ上限を上げるか、MOD やプラグインを減らしてください。"

    // ---- Android に止められたとき ----

    /** 終了コードが SIGKILL（137 / 9）か */
    fun isKilled(code: Int?) = code == 137 || code == 9

    const val KILLED_TITLE = "サーバーが Android に止められたようです"
    const val KILLED_BODY = "設定の「電池の最適化」を外し、端末の設定でこのアプリのバッテリーセーバーを「制限なし」にしてください。" +
        "続くときは、設定の「サーバーが勝手に止まるとき」を見てください。"
    const val KILLED_LOG = "※ Android に止められたようです（終了コード 137）。電池の最適化を外し、バッテリーセーバーを「制限なし」にしてください。" +
        "続くときは設定の「サーバーが勝手に止まるとき」を見てください"

    // ---- 設定の画面 ----

    /** 設定タブに足す行（自動の再起動、メモリの空き） */
    fun addStabilitySettings(act: MainActivity, parent: LinearLayout) {
        parent.add(act.sectionLabel("安定して動かす"))
        val c = act.card(4).apply { setPadding(act.dp(16), act.dp(4), act.dp(16), act.dp(4)) }
        c.add(act.switchRow(
            "落ちたら自動で再起動する",
            "10分に3回まで。起動の途中で続けて止まるときはしません",
            autoRestart(act),
        ) { setAutoRestart(act, it) })
        c.add(act.divider())
        val mi = memInfo(act)
        val warn = preStartWarning(act)
        c.add(act.valueRow(
            "スマホのメモリの空き",
            "約 ${gb(mi.availMem)} / ${gb(mi.totalMem)} GB",
            if (warn != null) "今のメモリ上限だと多すぎるかもしれません" else "今のメモリ上限なら大丈夫そうです",
        ))
        parent.add(c)
    }
}
