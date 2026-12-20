package jp.shiroai.pocketcube

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast

/** 1つの画面。MainActivity が積み重ねて表示する */
abstract class Screen(val act: MainActivity) {
    /** 作り直したときにスクロール位置を戻すため */
    var savedScroll = 0
    abstract fun build(): View
    open fun onShow() {}
    open fun onHide() {}
    /** true を返すと戻るボタンを自分で処理したことになる */
    open fun onBack(): Boolean = false
    open fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
}

/**
 * PocketCube Server の画面の入れ物。
 * 起動アニメ → 初回なら「ようこそ」、2回目からは「どうしますか？」→ … → ホーム（5つのタブ）
 */
class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private val stack = ArrayList<Screen>()
    /** 画面が見えている間だけ、各画面に onShow / onHide を送る */
    private var started = false

    private fun hideTop() { if (started) stack.lastOrNull()?.onHide() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = C.BG
        window.navigationBarColor = C.SURFACE
        root = FrameLayout(this).apply { setBackgroundColor(C.BG) }
        setContentView(root)

        // 通知（Android 13 以降は許可が要る）。断られてもサーバーは動く。状態が通知に出ないだけ。
        // 画面の回転などで作り直したときは聞き直さない
        if (savedInstanceState == null) askNotificationPermission()
        // ダウンの通知から開いたとき
        if (savedInstanceState == null && intent?.getBooleanExtra(Crash.EXTRA_OPEN, false) == true) openCrashRequested = true
        // アプリが裏で終わらされたあとに戻ってきたとき、ファイル選びの結果が元のタブに届くように
        savedInstanceState?.let { MainScreen.tabIndex = it.getInt("tab", MainScreen.tabIndex) }

        // サーバーが動いている（または準備中）とき、作り直しのときはアニメを飛ばしてホームへ
        if (!ServerManager.isIdle || savedInstanceState != null) {
            goHome()
        } else {
            replace(SplashScreen(this))
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_NOTIFY) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        // 断られたときに一度だけ知らせる（毎回出すとうるさいので）
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        if (!granted && !prefs.getBoolean("notifyDeniedShown", false)) {
            prefs.edit().putBoolean("notifyDeniedShown", true).apply()
            Toast.makeText(this, "通知がオフでもサーバーは動きます。状態は通知に出ません", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        private const val REQ_NOTIFY = 1
    }

    // ---- 画面の切り替え ----

    fun push(s: Screen) {
        hideTop()
        stack.add(s)
        show(s)
    }

    fun replace(s: Screen) {
        hideTop()
        if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
        stack.add(s)
        show(s)
    }

    /** 積んである画面を全部捨てて、これだけにする */
    fun reset(s: Screen) {
        hideTop()
        stack.clear()
        stack.add(s)
        show(s)
    }

    fun pop() {
        if (stack.size <= 1) { finish(); return }
        hideTop()
        stack.removeAt(stack.size - 1)
        show(stack.last())
    }

    private fun show(s: Screen) {
        root.removeAllViews()
        val v = s.build()
        root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(160).start()
        if (started) s.onShow()
    }

    /** 今の画面を作り直す（状態が変わったとき） */
    fun rebuild() {
        val s = stack.lastOrNull() ?: return
        if (started) s.onHide()
        root.removeAllViews()
        root.addView(s.build(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (started) s.onShow()
    }

    fun goHome() {
        if (Profiles.current(this) == null) reset(WelcomeScreen(this)) else reset(MainScreen(this))
    }

    /** 起動アニメのあとの行き先 */
    fun afterSplash() {
        val profiles = Profiles.all(this)
        when {
            profiles.isEmpty() -> reset(WelcomeScreen(this))
            else -> reset(StartScreen(this))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    fun back() {
        val top = stack.lastOrNull()
        if (top != null && top.onBack()) return
        pop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", MainScreen.tabIndex)
    }

    override fun onStart() {
        super.onStart()
        started = true
        stack.lastOrNull()?.onShow()
        ServerManager.addChangeListener(crashListener)
        if (openCrashRequested) { openCrashRequested = false; Crash.openFromNotification(this) }
        else Crash.askIfPending(this)
    }

    override fun onStop() {
        ServerManager.removeChangeListener(crashListener)
        stack.lastOrNull()?.onHide()
        started = false
        super.onStop()
    }

    // サーバーが落ちたら「開きますか？」を出す（画面が見えている間）
    private val crashListener: () -> Unit = { runOnUiThread { if (started && !isFinishing) Crash.askIfPending(this) } }
    private var openCrashRequested = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(Crash.EXTRA_OPEN, false)) {
            if (started) Crash.openFromNotification(this) else openCrashRequested = true
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        stack.lastOrNull()?.onActivityResult(requestCode, resultCode, data)
    }

    // ---- ちょっとした共通処理 ----

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    fun copy(label: String, s: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, s))
        toast("コピーしました")
    }

    fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("ブラウザを開けませんでした")
        }
    }

    fun confirm(title: String, msg: String, ok: String, danger: Boolean = false, onOk: () -> Unit) {
        val d = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title).setMessage(msg)
            .setPositiveButton(ok) { _, _ -> onOk() }
            .setNegativeButton("やめる", null)
            .show()
        if (danger) d.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(C.ERROR)
    }

    fun choose(title: String, items: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(items.toTypedArray()) { _, i -> onPick(i) }
            .setNegativeButton("やめる", null)
            .show()
    }

    fun ask(title: String, hint: String, value: String = "", number: Boolean = false, onOk: (String) -> Unit) {
        val e: EditText = input(hint, value, number)
        val box = vbox(20, 8).apply { add(e) }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> onOk(e.text.toString().trim()) }
            .setNegativeButton("やめる", null)
            .show()
    }
}
