package jp.shiroai.pocketcube

import android.content.Context
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException

/**
 * 構成の準備: 必要な Java を入れて、サーバー本体（ローダー）を入れる。
 * 進み具合は progress に書き、画面がそれを読む。
 * ダウンロードは失敗したら少し待って数回やり直す。チェックサムが分かるものは途中から続ける。
 */
object Installer {

    class Progress {
        @Volatile var running = false
        @Volatile var profileId: String? = null
        @Volatile var javaText = ""
        @Volatile var javaDone = false
        @Volatile var loaderText = ""
        @Volatile var loaderFraction = -1f
        @Volatile var loaderDone = false
        /** 失敗したときの、画面に出す短い説明 */
        @Volatile var error: String? = null
    }

    val progress = Progress()

    /** 今やっていること（失敗したときの説明に使う） */
    @Volatile private var stage = ""
    @Volatile private var lastChanged = 0L

    private fun log(s: String) = ServerManager.log(s)
    private fun changed() = ServerManager.notifyChanged()

    /** 進み具合の知らせは間引く（0.25秒おき） */
    private fun changedThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastChanged < 250) return
        lastChanged = now
        changed()
    }

    /** 終わるまで戻らない。成功したら true */
    fun setup(ctx: Context, p: Profile): Boolean {
        val pr = progress
        pr.running = true; pr.profileId = p.id; pr.error = null
        pr.javaDone = false; pr.loaderDone = false; pr.loaderFraction = -1f
        pr.javaText = "確認中"; pr.loaderText = "Java のあとで始めます"
        stage = "Java の確認"
        changed()
        try {
            ensureJava(ctx, p.java)
            pr.javaDone = true; pr.javaText = "Java ${p.java}（準備できています）"
            changed()
            if (!p.installed) {
                installServer(ctx, p)
                stage = "起動の設定"
                p.launch = launchArgs(ctx, p)
                if (p.launch.isEmpty()) throw IllegalStateException("起動のしかたが分かりませんでした")
                p.installed = true
                Profiles.save(ctx, p)
            }
            pr.loaderDone = true; pr.loaderFraction = 1f
            pr.loaderText = "${p.type.label} の準備ができました"
            log("準備ができました: ${p.description}")
            return true
        } catch (e: Throwable) {
            log("準備でエラー（$stage）: ${e.javaClass.simpleName}: ${e.message}")
            pr.error = "$stage の途中で止まりました。${friendly(e)}" +
                if (isNetwork(e)) "\nダウンロードできた分は残してあるので、やり直すと続きから進みます。" else ""
            return false
        } finally {
            pr.running = false
            changed()
        }
    }

    // ---- 失敗の見分けと説明 ----

    private fun chain(e: Throwable) = generateSequence(e) { it.cause }.take(8).toList()

    private fun isNoSpace(e: Throwable) = e.message?.let { it.contains("ENOSPC") || it.contains("No space left") } == true

    /** 通信のせいで失敗したか（やり直すと直る見込みがあるか） */
    private fun isNetwork(e: Throwable) = chain(e).none { isNoSpace(it) } && chain(e).any {
        it is IOException ||
            it.message?.let { m -> m.contains("チェックサム") || m.startsWith("HTTP 5") || m.startsWith("HTTP 429") } == true
    }

    /** 例外を、画面に出す短い日本語にする */
    fun friendly(e: Throwable): String {
        val all = chain(e)
        return when {
            all.any { isNoSpace(it) } -> "端末の空き容量が足りません。"
            all.any { it is UnknownHostException } -> "インターネットにつながっていないようです。"
            all.any { it is SocketTimeoutException } -> "通信が止まって時間切れになりました。"
            all.any { it is ConnectException || it is NoRouteToHostException } -> "配布元のサーバーにつながりませんでした。"
            all.any { it is SSLException } -> "安全な通信ができませんでした。端末の日付と時刻が合っているか確かめてください。"
            all.any { it is SocketException || it is EOFException || it.message?.contains("unexpected end of stream") == true } ->
                "通信が途中で切れました。"
            else -> e.message ?: e.javaClass.simpleName
        }
    }

    /** 通信の失敗なら、3秒・9秒と待ってやり直す（全部で3回） */
    private fun <T> retrying(what: String, tries: Int = 3, block: () -> T): T {
        var wait = 3_000L
        var i = 1
        while (true) {
            try {
                return block()
            } catch (e: Exception) {
                if (i >= tries || !isNetwork(e)) throw e
                log("$what に失敗しました（${friendly(e)}）。${wait / 1000}秒後にもう一度やります")
                Thread.sleep(wait)
                wait *= 3
                i++
            }
        }
    }

    /**
     * ダウンロードして保存する。途中のものは .part に置き、そろってから名前を変える。
     * チェックサムが分かるときだけ、前回の .part の続きから取る（Range）。
     */
    private fun download(url: String, dest: File, sha1: String? = null, sha256: String? = null, onProgress: (Long, Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        val canResume = sha1 != null || sha256 != null
        if (!canResume) part.delete()
        var have = if (part.isFile) part.length() else 0L
        val conn = openWithRange(url, have)
        try {
            val code = conn.responseCode
            val append = when {
                code == 206 && have > 0 -> true
                code == 200 -> { have = 0; false }
                code == 416 && have > 0 -> { part.delete(); throw IOException("途中のファイルが合わないので、最初から取り直します") }
                else -> throw IllegalStateException("HTTP $code: $url")
            }
            if (append) log("  続きから取ります（${have / 1_000_000}MB 済み）")
            val len = conn.contentLengthLong
            val total = if (len > 0) have + len else -1L
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = have
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                    if (total > 0 && done < total) throw EOFException("unexpected end of stream")
                }
            }
        } finally {
            conn.disconnect()
        }
        // そろったファイル全体でチェックサムを確かめる
        if (canResume) {
            val md = MessageDigest.getInstance(if (sha256 != null) "SHA-256" else "SHA-1")
            part.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (!hex.equals(sha256 ?: sha1, ignoreCase = true)) {
                part.delete()
                throw IllegalStateException("チェックサムが一致しません: ${dest.name}")
            }
        }
        dest.delete()
        if (!part.renameTo(dest)) throw IOException("保存できませんでした: ${dest.path}")
    }

    /** 転送（http→https なども）をたどって開く。続きから取るときは Range を付ける */
    private fun openWithRange(url: String, from: Long): HttpURLConnection {
        var u = url
        repeat(5) {
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", Catalog.USER_AGENT)
            if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("HTTP $code: $u")
                conn.disconnect()
                u = URL(URL(u), loc).toString()
                return@repeat
            }
            return conn
        }
        throw IllegalStateException("転送が多すぎます: $url")
    }

    /** 空き容量を確かめる */
    private fun checkSpace(dir: File, need: Long) {
        val free = dir.usableSpace
        if (need > 0 && free in 1 until need) {
            throw IOException("No space left（あと約 ${(need - free) / 1_000_000}MB 必要）")
        }
    }

    // ---- Java ----

    fun ensureJava(ctx: Context, major: Int) {
        val runner = JavaRunner(ctx.filesDir, ctx.cacheDir, ::log)
        if (runner.findJavaHome(major) != null) return
        val pr = progress
        val usr = runner.usrDir.apply { mkdirs() }
        val repo = TermuxRepo(::log)
        stage = "Java のパッケージ一覧の取得"
        pr.javaText = "パッケージの一覧を取得中"; changed()
        val index = retrying("パッケージ一覧の取得") { repo.loadIndex() }
        val pkgs = repo.resolve(index, "openjdk-$major")
        if (pkgs.none { it.name == "openjdk-$major" }) throw IllegalStateException("Termux に openjdk-$major が見つかりません")
        // 前に入れたものと同じ版のパッケージは飛ばす（Java 17 と 21 で共通のライブラリなど）
        val stamp = File(usr, ".pocketcube-pkgs")
        val have = if (stamp.isFile) stamp.readLines().filter { it.contains('=') }
            .associate { it.substringBefore('=') to it.substringAfter('=') }.toMutableMap() else mutableMapOf()
        val todo = pkgs.filter { have[it.name] != it.version || it.name == "openjdk-$major" }
        val total = todo.sumOf { maxOf(it.size, 0) }
        log("Java $major に必要なパッケージ ${todo.size} 個（合計 約${total / 1_000_000}MB）")
        // 展開すると数倍になるので、余裕を見て確かめる
        checkSpace(usr, total * 4)
        // 終わるまで「入れている途中」の印を置く（途中で止まったら次回やり直す）
        runner.installingMark(major).writeText("installing\n")
        val extractor = DebExtractor(usr, ::log)
        val tmp = File(ctx.cacheDir, "debs").apply { mkdirs() }
        for ((i, pkg) in todo.withIndex()) {
            stage = "Java のダウンロード"
            val head = "ダウンロード中 ${i + 1} / ${todo.size}（${pkg.name}）"
            pr.javaText = head; changed()
            val deb = File(tmp, "${pkg.name}.deb")
            var lastLogged = 0L
            retrying("${pkg.name} のダウンロード") {
                download("${TermuxRepo.MAIN_BASE}/${pkg.filename}", deb, sha256 = pkg.sha256) { done, all ->
                    val t = if (all > 0) all else pkg.size
                    if (t > 0) {
                        pr.javaText = "$head ${(done * 100 / t).toInt()}%"
                        changedThrottled()
                    }
                    if (t > 5_000_000 && done - lastLogged > 10_000_000) {
                        lastLogged = done
                        log("    ${done / 1_000_000}MB / ${t / 1_000_000}MB")
                    }
                }
            }
            stage = "Java の展開"
            pr.javaText = "展開中 ${i + 1} / ${todo.size}（${pkg.name}）"; changed()
            extractor.extract(deb)
            deb.delete()
            have[pkg.name] = pkg.version
            stamp.writeText(have.entries.joinToString("\n") { "${it.key}=${it.value}" })
        }
        stage = "Java の動作確認"
        pr.javaText = "動作確認中"; changed()
        runner.installingMark(major).delete()
        val code = runner.version(major)
        if (code != 0) {
            runner.installingMark(major).writeText("failed\n")
            throw IllegalStateException("Java $major が動きませんでした（終了コード $code）。このログを送ってください")
        }
    }

    // ---- サーバー本体 ----

    private fun installServer(ctx: Context, p: Profile) {
        val pr = progress
        val dir = Profiles.serverDir(ctx, p)
        val runner = JavaRunner(ctx.filesDir, ctx.cacheDir, ::log)
        fun dl(url: String, dest: File, sha1: String? = null, sha256: String? = null) {
            stage = "サーバー本体のダウンロード"
            log("ダウンロード: $url")
            retrying("${dest.name} のダウンロード") {
                download(url, dest, sha1, sha256) { done, all ->
                    if (all > 0) {
                        val f = done.toFloat() / all
                        pr.loaderFraction = f
                        pr.loaderText = "ダウンロード中 ${(f * 100).toInt()}%"
                    } else {
                        pr.loaderFraction = -1f
                        pr.loaderText = "ダウンロード中 ${done / 1_000_000}MB"
                    }
                    changedThrottled()
                }
            }
        }
        fun runJava(args: List<String>, workDir: File, tries: Int = 1) {
            stage = "インストール"
            var attempt = 1
            while (true) {
                val pb = runner.processBuilder(p.java, args, workDir) ?: throw IllegalStateException("Java ${p.java} が見つかりません")
                val proc = pb.start()
                var count = 0
                proc.inputStream.bufferedReader().forEachLine { line ->
                    log("  $line")
                    count++
                    if (count % 5 == 0) { pr.loaderText = "インストール中（${line.take(60)}）"; changedThrottled() }
                }
                val code = proc.waitFor()
                if (code == 0) return
                if (attempt >= tries) throw IllegalStateException("インストーラーが失敗しました（終了コード $code）。ログに原因が出ていることがあります")
                // ライブラリの取得中に通信が切れることがあるので、もう一度だけ（取得済みの分は使い回される）
                log("インストーラーが失敗しました（終了コード $code）。5秒後にもう一度やります")
                Thread.sleep(5_000)
                attempt++
            }
        }

        pr.loaderText = "ダウンロードを準備中"; pr.loaderFraction = -1f; changed()
        checkSpace(dir.apply { mkdirs() }, 300_000_000)
        when (p.type) {
            ServerType.FORGE, ServerType.NEOFORGE -> {
                val v = p.loader ?: throw IllegalStateException("バージョンが決まっていません")
                val url = if (p.type == ServerType.FORGE) Catalog.forgeInstallerUrl(p.mc, v) else Catalog.neoInstallerUrl(v)
                val inst = File(ctx.cacheDir, url.substringAfterLast('/'))
                dl(url, inst)
                pr.loaderFraction = -1f; pr.loaderText = "インストール中（ライブラリを取得します。数分かかります）"; changed()
                runJava(listOf("-jar", inst.path, "--installServer", dir.path), dir, tries = 2)
                inst.delete()
            }
            ServerType.FABRIC -> {
                val v = p.loader ?: throw IllegalStateException("バージョンが決まっていません")
                stage = "サーバー本体のダウンロード"
                dl(Catalog.fabricLauncherUrl(p.mc, v), File(dir, "fabric-server-launch.jar"))
                // 起動用の jar は、初回起動のときに公式サーバー本体を取りに行く。先に置いておく
                val (url, sha1) = retrying("サーバー本体の情報の取得") { Catalog.vanillaDownload(p.mc) }
                dl(url, File(dir, "server.jar"), sha1 = sha1)
            }
            ServerType.QUILT -> {
                val v = p.loader ?: throw IllegalStateException("バージョンが決まっていません")
                val work = File(ctx.cacheDir, "quilt-install").apply { deleteRecursively(); mkdirs() }
                val inst = File(work, "quilt-installer.jar")
                dl(Catalog.QUILT_INSTALLER, inst)
                pr.loaderFraction = -1f; pr.loaderText = "インストール中"; changed()
                // インストーラーは作業フォルダの中の server/ に入れるので、あとで構成のフォルダへ移す
                runJava(listOf("-jar", inst.path, "install", "server", p.mc, v, "--download-server"), work, tries = 2)
                val out = File(work, "server")
                if (!out.isDirectory) throw IllegalStateException("Quilt のインストール結果が見つかりません")
                out.copyRecursively(dir, overwrite = true)
                work.deleteRecursively()
            }
            ServerType.PAPER -> {
                stage = "サーバー本体のダウンロード"
                val build = p.loader ?: throw IllegalStateException("ビルドが決まっていません")
                val (url, sha) = retrying("Paper の情報の取得") { Catalog.paperDownload(p.mc, build) }
                dl(url, File(dir, "paper.jar"), sha256 = sha)
            }
            ServerType.VANILLA -> {
                stage = "サーバー本体のダウンロード"
                val (url, sha1) = retrying("サーバー本体の情報の取得") { Catalog.vanillaDownload(p.mc) }
                dl(url, File(dir, "server.jar"), sha1 = sha1)
            }
        }
    }

    /** java の後ろに付ける起動の引数（メモリの指定は別に付ける） */
    fun launchArgs(ctx: Context, p: Profile): List<String> {
        val dir = Profiles.serverDir(ctx, p)
        return when (p.type) {
            ServerType.FORGE, ServerType.NEOFORGE -> launchArgsFromRunSh(dir, p)
            ServerType.FABRIC -> listOf("-jar", "fabric-server-launch.jar", "nogui")
            ServerType.QUILT -> listOf("-jar", "quilt-server-launch.jar", "nogui")
            ServerType.PAPER -> listOf("-jar", "paper.jar", "nogui")
            ServerType.VANILLA -> listOf("-jar", "server.jar", "nogui")
        }
    }

    /**
     * Forge / NeoForge のインストーラーが作る run.sh から、java の引数を取り出す。
     * 例: java @user_jvm_args.txt @libraries/net/minecraftforge/forge/1.20.1-47.4.28/unix_args.txt "$@"
     * 新しい版で jar 起動（-jar ...-shim.jar）になっていても、同じやり方で読める。
     */
    fun launchArgsFromRunSh(dir: File, p: Profile): List<String> {
        val runSh = File(dir, "run.sh")
        if (runSh.isFile) {
            val line = runSh.readLines().map { it.trim() }.lastOrNull { it.startsWith("java ") }
            if (line != null) {
                val tokens = Regex("\"[^\"]*\"|\\S+").findAll(line).map { it.value.trim('"') }.toList().drop(1)
                    .filter { it != "@user_jvm_args.txt" && it != "\$@" }
                if (tokens.isNotEmpty()) return tokens + "nogui"
            }
        }
        // run.sh が無いとき: unix_args.txt を探す
        val group = if (p.type == ServerType.NEOFORGE) "net/neoforged/neoforge" else "net/minecraftforge/forge"
        val args = File(dir, "libraries/$group").listFiles()
            ?.map { File(it, "unix_args.txt") }?.filter { it.exists() }?.maxByOrNull { it.parentFile!!.name }
        return if (args != null) listOf("@" + args.relativeTo(dir).path, "nogui") else emptyList()
    }
}
