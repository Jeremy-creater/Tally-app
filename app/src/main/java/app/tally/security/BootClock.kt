package app.tally.security

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import app.tally.core.lock.BootTime

/**
 * 密码等待用的时钟：系统记的开机次数 + 开机后流逝时间。两个都不随手机时间的改动变化。
 * 读不到开机次数时记 -1，这时只能靠“开机后时间倒退”发现重启。
 */
fun androidBootClock(context: Context): () -> BootTime {
    val resolver = context.applicationContext.contentResolver
    return {
        BootTime(Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1).toString(), SystemClock.elapsedRealtime())
    }
}
