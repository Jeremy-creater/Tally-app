package app.tally

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ProcessLifecycleOwner
import app.tally.notify.ListenerAccess
import app.tally.ui.AppContainer
import app.tally.ui.TallyApp
import app.tally.ui.invest.ScanInbox
import app.tally.ui.invest.clearScanCache
import app.tally.ui.invest.scanCacheDir

/**
 * 唯一的界面。是 FragmentActivity 是因为系统指纹验证框（BiometricPrompt）需要它。
 * 窗口设了 FLAG_SECURE：不能截屏录屏，最近任务里不显示内容；Android 13+ 再关掉最近任务的截图。
 * 开着应用锁时，关掉后重新打开要重新解锁；开着密码的投资账本也要重新输它的密码。
 * 带 [ACTION_RECORD] 打开（桌面小部件“记一笔”）时直接去记账页；开着应用锁时先解锁。
 * App 已经开着时再点小部件，走 [onNewIntent]（清单里 launchMode 是 singleTop）。
 * 带图片分享打开时走识别图片录入（F20）；开着应用锁时同样先解锁。
 */
class MainActivity : FragmentActivity() {
    /** 有没有一个还没处理的“去记账页”请求；界面处理后清掉。 */
    private val recordRequested = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        // 转屏等重建时（savedInstanceState 不为空）不再重复处理当初打开时的意图
        if (savedInstanceState == null && intent.isRecord()) recordRequested.value = true
        val container = AppContainer.get(this)
        val inbox = ViewModelProvider(this)[ScanInbox::class.java]
        // 进程里第一次打开：清掉上次残留的拍照缓存，还在等相机或等核对的那张不删
        if (!container.scanCacheCleaned) {
            container.scanCacheCleaned = true
            clearScanCache(scanCacheDir(this), inbox.keptFiles())
        }
        if (savedInstanceState == null) receiveImages(intent)
        // 全新打开（不是转屏等重建）：进程还活着也要重新解锁。要在画界面之前做
        // 投资账本密码同样：全新打开时开着密码的账本全部重新锁上，转屏等重建不锁
        if (savedInstanceState == null) {
            container.appLock.onFreshLaunch()
            container.ledgerLock.onFreshLaunch()
        }
        // 同一个对象重复注册不会重复回调（转屏重建时也安全）
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.appLock)
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.ledgerLock)
        setContent {
            TallyApp(
                container,
                recordRequested = recordRequested.value,
                onRecordRequestHandled = { recordRequested.value = false },
            )
        }
    }

    /** 每次回到前台补记周期账（锁着也记），顺便重定闹钟、请系统重新连上通知监听：有的手机系统会把它们清掉。 */
    override fun onStart() {
        super.onStart()
        AppContainer.get(this).automation?.catchUpInBackground(announceMissingRate = false)
        ListenerAccess.rebindIfGranted(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.isRecord()) recordRequested.value = true
        receiveImages(intent)
    }

    /** 分享进来的图片先记下，界面决定记到哪本账本。从最近任务重开时不再处理一遍。 */
    private fun receiveImages(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.type?.startsWith("image/") != true) return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
            else -> return
        }
        if (uris.isNotEmpty()) ViewModelProvider(this)[ScanInbox::class.java].share(uris.map(Uri::toString))
    }

    private fun Intent?.isRecord(): Boolean =
        this?.action == ACTION_RECORD && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

    companion object {
        /** 桌面小部件用的动作：打开记账页。 */
        const val ACTION_RECORD = "app.tally.action.RECORD"
    }
}
