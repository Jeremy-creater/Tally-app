package app.tally.ui.invest

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.tally.security.LedgerLockObserver
import java.io.File

/** 投资账本里和识别图片有关的东西：等着核对的一批图，和记一笔页上的两个按钮。 */
class ScanEntry(
    val request: ScanRequest?,
    val images: (ScanRequest) -> List<ScanImage>,
    /** 参数是记一笔页上选着的标的（F20-24）；没选是 null。 */
    val takePhoto: (Long?) -> Unit,
    val pickImages: (Long?) -> Unit,
    val loaded: () -> Unit,
    val close: () -> Unit,
)

/**
 * 必须放在锁屏判断之前：在相机或选图界面停久了回来 App 会上锁，接结果的地方要一直在。
 * 结果只先记进 [inbox]，解锁后才认图。拍照用系统相机（不需要相机权限），选图用系统的照片选择器（不需要存储权限）。
 * 打开相机、照片选择器前告诉 [ledgerLock]（回来不要账本密码，F22-3）；结果回来（含取消）或打不开时收回。
 */
@Composable
fun rememberScanEntry(inbox: ScanInbox, ledgerId: Long, ledgerLock: LedgerLockObserver): ScanEntry {
    val context = LocalContext.current.applicationContext
    val dir = scanCacheDir(context)
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ledgerLock.ownLaunchReturned(); inbox.photoResult(dir, it) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        ledgerLock.ownLaunchReturned()
        inbox.pickResult(dir, ledgerId, uris.map(Uri::toString))
    }
    fun missing(what: String) = Toast.makeText(context, "手机上没有能用的$what", Toast.LENGTH_SHORT).show()

    return ScanEntry(
        request = inbox.request?.takeIf { it.ledgerId == ledgerId },
        images = { request ->
            val uris = request.photo?.let { listOf(Uri.fromFile(File(dir, it))) } ?: request.uris.map(Uri::parse)
            uris.map { uri -> ScanImage { decodeScanImage(context.contentResolver, uri) } }
        },
        takePhoto = { securityId ->
            val file = inbox.newPhoto(dir, ledgerId, securityId)
            ledgerLock.markOwnLaunch()
            try {
                camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            } catch (e: ActivityNotFoundException) {
                ledgerLock.ownLaunchReturned()
                inbox.photoResult(dir, false)
                missing("相机")
            }
        },
        pickImages = { securityId ->
            inbox.pickStarted(ledgerId, securityId)
            ledgerLock.markOwnLaunch()
            try {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (e: ActivityNotFoundException) {
                ledgerLock.ownLaunchReturned()
                inbox.pickResult(dir, ledgerId, emptyList())
                missing("相册")
            }
        },
        loaded = { inbox.loaded(dir) },
        close = { inbox.close(dir) },
    )
}
