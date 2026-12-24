package app.tally.ui.invest

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import app.tally.ui.FormSessions
import java.io.File

/**
 * 一批等着核对的图：记进账本 [ledgerId]。[uris] 是分享或选中的图；拍照时是缓存里的文件名 [photo]。
 * [session] 见 [FormSessions]。[securityId] 是拍照或选图时记一笔页上选着的标的（F20-24），分享进来的没有。
 */
data class ScanRequest(val session: Int, val ledgerId: Long, val uris: List<String>, val photo: String?, val securityId: Long? = null)

/**
 * 三个入口（拍照、选图片、分享）收到的图先放在这里，解锁后由投资账本画核对页。跟着界面走，锁屏、转屏都不丢；
 * 进程被系统收掉后从保存的状态里取回（等相机时常见）。缓存里的照片认完或放弃就删。
 */
class ScanInbox(private val saved: SavedStateHandle) : ViewModel() {
    /** 分享进来、还没决定记到哪本的图。 */
    var shared by mutableStateOf<List<String>?>(saved.get<ArrayList<String>>(SHARED))
        private set

    var request by mutableStateOf(restore())
        private set

    fun share(uris: List<String>) {
        saved[SHARED] = ArrayList(uris)
        shared = uris
    }

    fun sharedHandled() {
        saved.remove<ArrayList<String>>(SHARED)
        shared = null
    }

    fun open(dir: File, ledgerId: Long, uris: List<String>) = put(dir, ledgerId, uris, null)

    /** 要去选图：记下此时的账本和选着的标的，进程被收掉也还在。 */
    fun pickStarted(ledgerId: Long, securityId: Long?) {
        saved[PICK_LEDGER] = ledgerId
        saved[PICK_SECURITY] = securityId
    }

    /** 从选图界面回来，图记进账本 [ledgerId]；[uris] 为空表示取消了。账本和去选图时不同就不带标的。 */
    fun pickResult(dir: File, ledgerId: Long, uris: List<String>) {
        val from = saved.remove<Long>(PICK_LEDGER)
        val securityId = saved.remove<Long>(PICK_SECURITY)
        if (uris.isNotEmpty()) put(dir, ledgerId, uris, null, securityId.takeIf { from == ledgerId })
    }

    /** 要拍一张照：返回相机该写到的文件。 */
    fun newPhoto(dir: File, ledgerId: Long, securityId: Long? = null): File {
        dir.mkdirs()
        val file = File.createTempFile("photo-", ".jpg", dir)
        saved[PENDING_PHOTO] = file.name
        saved[PENDING_LEDGER] = ledgerId
        saved[PENDING_SECURITY] = securityId
        return file
    }

    /** 从相机回来；[taken] 为假表示取消了。 */
    fun photoResult(dir: File, taken: Boolean) {
        val name = saved.remove<String>(PENDING_PHOTO) ?: return
        val ledgerId = saved.remove<Long>(PENDING_LEDGER) ?: return
        val securityId = saved.remove<Long>(PENDING_SECURITY)
        if (taken) put(dir, ledgerId, emptyList(), name, securityId) else File(dir, name).delete()
    }

    /** 图都认完了：缓存里的照片不用了。 */
    fun loaded(dir: File) {
        request?.photo?.let { File(dir, it).delete() }
    }

    fun close(dir: File) {
        loaded(dir)
        saved.remove<Int>(SESSION)
        request = null
    }

    /** 缓存里还要用的文件名。 */
    fun keptFiles(): Set<String> = setOfNotNull(saved.get<String>(PENDING_PHOTO), request?.photo)

    private fun put(dir: File, ledgerId: Long, uris: List<String>, photo: String?, securityId: Long? = null) {
        loaded(dir)
        val next = ScanRequest(FormSessions.next(request?.session ?: 0), ledgerId, uris, photo, securityId)
        saved[SESSION] = next.session
        saved[LEDGER] = next.ledgerId
        saved[URIS] = ArrayList(next.uris)
        saved[PHOTO] = next.photo
        saved[SECURITY] = next.securityId
        request = next
    }

    private fun restore(): ScanRequest? {
        val session = saved.get<Int>(SESSION) ?: return null
        return ScanRequest(session, saved.get<Long>(LEDGER) ?: return null, saved.get<ArrayList<String>>(URIS).orEmpty(), saved[PHOTO], saved[SECURITY])
    }

    private companion object {
        const val SHARED = "shared"
        const val SESSION = "session"
        const val LEDGER = "ledger"
        const val URIS = "uris"
        const val PHOTO = "photo"
        const val PENDING_PHOTO = "pendingPhoto"
        const val PENDING_LEDGER = "pendingLedger"
        const val PENDING_SECURITY = "pendingSecurity"
        const val PICK_LEDGER = "pickLedger"
        const val PICK_SECURITY = "pickSecurity"
        const val SECURITY = "security"
    }
}
