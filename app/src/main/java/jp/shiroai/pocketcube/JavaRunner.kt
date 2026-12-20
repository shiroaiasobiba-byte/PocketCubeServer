package jp.shiroai.pocketcube

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * ダウンロードした Java（Termux の OpenJDK 17 / 21 / 25）を起動する。
 *
 * Android 10 以降、アプリが自分で書き込んだファイルは直接 exec できない。
 * そこで Android 自身のローダー /system/bin/linker64 に java を読み込ませて起動する。
 */
class JavaRunner(private val filesDir: File, private val cacheDir: File, private val log: (String) -> Unit) {

    val usrDir = File(filesDir, "usr")

    /** 入れている途中の印（ダウンロードや展開が途中で止まったら残る） */
    fun installingMark(major: Int) = File(usrDir, ".installing-java-$major")

    /** usr/lib/jvm/java-<major>-openjdk を探す。入れている途中で止まったものは無いことにする */
    fun findJavaHome(major: Int): File? {
        if (installingMark(major).exists()) return null
        val jvm = File(usrDir, "lib/jvm")
        val exact = File(jvm, "java-$major-openjdk")
        if (File(exact, "bin/java").exists()) return exact
        return jvm.listFiles()?.sortedBy { it.name }
            ?.firstOrNull { it.name.startsWith("java-$major") && File(it, "bin/java").exists() }
    }

    fun installedMajors(): List<Int> = listOf(17, 21, 25).filter { findJavaHome(it) != null }

    fun environment(javaHome: File): Map<String, String> {
        val tmp = File(cacheDir, "tmp").apply { mkdirs() }
        return mapOf(
            // lib/server（libjvm.so のある場所）はわざと入れない。
            // 入れると java が LD_LIBRARY_PATH を直すために自分を再起動しようとして、
            // linker64 経由だと起動元のパスが消えて失敗する（試作1の「expected absolute path」）。
            "LD_LIBRARY_PATH" to listOf(File(javaHome, "lib"), File(usrDir, "lib")).joinToString(":") { it.path },
            "JAVA_HOME" to javaHome.path,
            "HOME" to filesDir.path,
            "TMPDIR" to tmp.path,
            "PREFIX" to usrDir.path,
            // 文字コードを UTF-8 にする（日本語が ? にならないように）
            "LANG" to "C.UTF-8",
            // 端末ではないことを伝える（色の記号や行の編集を使わせない）
            "TERM" to "dumb",
        )
    }

    /**
     * linker64 経由で java を起動する ProcessBuilder を作る（まだ起動はしない）。
     * インストーラーやサーバー本体はこれで動かす。
     */
    fun processBuilder(major: Int, args: List<String>, workDir: File): ProcessBuilder? {
        val javaHome = findJavaHome(major) ?: return null
        val tmp = File(cacheDir, "tmp").apply { mkdirs() }
        val cmd = listOf(
            "/system/bin/linker64", File(javaHome, "bin/java").path,
            // Termux 版の Java は一時フォルダが Termux の場所になっているので、アプリ内に変える
            "-Djava.io.tmpdir=${tmp.path}",
            "-Duser.home=${filesDir.path}",
            // スマホの回線では IPv6 がうまく使えないことがあるので IPv4 だけにする（試作4でログインが通った設定）
            "-Djava.net.preferIPv4Stack=true",
            // 中間証明書を送ってこないサーバーでも検証できるように、足りない証明書を取りに行かせる
            "-Dcom.sun.security.enableAIAcaIssuers=true",
        ) + trustStoreArgs(javaHome) + args
        val pb = ProcessBuilder(cmd).directory(workDir).redirectErrorStream(true)
        pb.environment().putAll(environment(javaHome))
        return pb
    }

    /** java -version を試す。終了コードを返す */
    fun version(major: Int): Int? {
        val pb = processBuilder(major, listOf("-version"), filesDir) ?: return null
        return try {
            val p = pb.start()
            val t = Thread { p.inputStream.bufferedReader().forEachLine { log("  $it") } }
            t.start()
            if (!p.waitFor(60, TimeUnit.SECONDS)) p.destroyForcibly()
            t.join(2000)
            p.exitValue()
        } catch (e: Exception) {
            log("Java を起動できませんでした: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    /** Java の証明書ストア（cacerts）。Termux 版はシンボリックリンクなので実体をたどる */
    fun cacertsFile(javaHome: File): File? {
        val link = File(javaHome, "lib/security/cacerts")
        val real = try { link.canonicalFile } catch (e: Exception) { link }
        return real.takeIf { it.isFile && it.length() > 0 }
    }

    private fun trustStoreArgs(javaHome: File): List<String> =
        cacertsFile(javaHome)?.let { listOf("-Djavax.net.ssl.trustStore=${it.path}") } ?: emptyList()
}
