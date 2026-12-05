package com.example.freeze.shell

import android.content.Context
import android.os.Bundle
import androidx.annotation.Keep
import java.util.concurrent.TimeUnit

/**
 * 由 Shizuku 以 shell 身份加载的 UserService（运行在独立进程，uid=2000 或 root）。
 * 应用侧通过 AIDL 调它执行命令，因此业务层无需任何隐藏 API。
 *
 * 注意：
 * - 构造函数 (Context) 是 Shizuku API v13 起支持的注入形式；无参构造保留兼容。
 * - destroy() 的事务号 16777114 由 Shizuku 保留，只负责退出进程。
 */
@Keep
class ShellService @Keep constructor(
    @Suppress("UNUSED_PARAMETER") context: Context?
) : IShellService.Stub() {

    @Keep
    constructor() : this(null)

    override fun destroy() {
        System.exit(0)
    }

    override fun exec(command: String, timeoutSeconds: Int): Bundle {
        val bundle = Bundle()
        val seconds = timeoutSeconds.coerceIn(1, 120)
        val process = try {
            ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(false)
                .start()
        } catch (t: Throwable) {
            bundle.putInt(KEY_EXIT_CODE, -1)
            bundle.putString(KEY_STDOUT, "")
            bundle.putString(KEY_STDERR, "启动命令失败: ${t.message}")
            bundle.putBoolean(KEY_TIMED_OUT, false)
            return bundle
        }

        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val outReader = Thread {
            runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { stdout.append(it.readText()) }
            }
        }.apply { isDaemon = true; start() }
        val errReader = Thread {
            runCatching {
                process.errorStream.bufferedReader(Charsets.UTF_8).use { stderr.append(it.readText()) }
            }
        }.apply { isDaemon = true; start() }

        val finished = try {
            process.waitFor(seconds.toLong(), TimeUnit.SECONDS)
        } catch (t: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            runCatching { process.destroyForcibly() }
        }
        outReader.join(1500)
        errReader.join(1500)

        bundle.putInt(KEY_EXIT_CODE, if (finished) runCatching { process.exitValue() }.getOrDefault(-1) else -1)
        bundle.putString(KEY_STDOUT, stdout.toString())
        bundle.putString(KEY_STDERR, stderr.toString())
        bundle.putBoolean(KEY_TIMED_OUT, !finished)
        return bundle
    }

    companion object {
        const val KEY_EXIT_CODE = "exitCode"
        const val KEY_STDOUT = "stdout"
        const val KEY_STDERR = "stderr"
        const val KEY_TIMED_OUT = "timedOut"
    }
}
