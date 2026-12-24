package app.tally.ui.invest

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.PriceParser
import app.tally.core.invest.QuantityParser
import app.tally.core.invest.TradeType
import app.tally.core.invest.scan.AmountCheck
import app.tally.core.invest.scan.ReviewDraft
import app.tally.core.invest.scan.ReviewField
import app.tally.core.invest.scan.ReviewFlag
import app.tally.core.invest.scan.ReviewRow
import app.tally.core.invest.scan.ReviewRules
import app.tally.core.invest.scan.ScanLibrary
import app.tally.core.invest.scan.ScanParser
import app.tally.core.invest.scan.ScanRect
import app.tally.core.invest.scan.SecurityPick
import app.tally.core.money.MoneyResult
import app.tally.core.ocr.OcrImage
import app.tally.data.invest.BatchRefusal
import app.tally.data.invest.BatchSaveResult
import app.tally.data.invest.InvestRepository
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ScanPhase { IDLE, READING, REVIEW, DONE }

/** 下拉里的一项。 */
data class ScanOption(val id: Long, val label: String)

/** 核对页上的一笔：[draft] 是可改的内容，[result] 是按规则算出来的，其余是显示用的文字。 */
data class ScanRowUi(
    val id: Int,
    val draft: ReviewDraft,
    val result: ReviewRow,
    val checked: Boolean,
    /** 原图里这一笔的那一块，对照用。 */
    val crop: Bitmap?,
    val title: String,
    val total: String,
    val detail: String,
    val timeText: String,
    /** 修改页上的时间：年月日 时分。 */
    val fullTime: String,
    val tags: List<String>,
    /** 列表上直接显示的不能保存的原因（“请选组合”用按钮表示，不在这里）。 */
    val problems: List<String>,
    val needsPortfolio: Boolean,
    val securityLabel: String,
    val securityOptions: List<ScanOption>,
    val portfolioName: String?,
    val portfolioOptions: List<ScanOption>,
)

data class ScanUi(
    val session: Int = 0,
    val phase: ScanPhase = ScanPhase.IDLE,
    /** 正在认第几张、一共几张。 */
    val current: Int = 0,
    val total: Int = 0,
    val rows: List<ScanRowUi> = emptyList(),
    /** 读不出来或没认出记录的图有几张。 */
    val notice: String? = null,
    val saving: Boolean = false,
    /** 没保存成的原因。 */
    val message: String? = null,
    val errorRow: Int? = null,
    val today: LocalDate = LocalDate.EPOCH,
) {
    val saveCount: Int get() = rows.count { it.checked }
}

/**
 * 识别图片后的核对页（F20-3）：认图、让用户改和勾选、整批保存。规则全在 [ReviewRules]，这里每改一处就整批重算。
 * 用户手动勾过或取消过的行，之后怎么重算都按他的。图认完只留每一笔的那一小块，离开页面就丢掉（F20-10）。
 * 保存过的会话号记在 [saved] 里：页面重建后同一批图不会再认、再存一次。
 */
class InvestScanViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
    private val engine: ScanEngine,
    private val saved: SavedStateHandle = SavedStateHandle(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _state = MutableStateFlow(ScanUi())
    val state: StateFlow<ScanUi> = _state.asStateFlow()

    private data class Item(val id: Int, val draft: ReviewDraft, val crop: Bitmap?, val checked: Boolean? = null)

    private class Recognised(val draftsFrom: List<Pair<app.tally.core.invest.scan.RecognizedTrade, Bitmap?>>, val failed: Int, val empty: Int)

    private var items: List<Item> = emptyList()
    private var library = ScanLibrary(emptyList(), emptyList())
    private var portfolioNames: Map<Long, String> = emptyMap()
    private var job: Job? = null

    /**
     * 开始认一批图。同一个 [session] 再调用什么都不做（转屏、解锁回来时改过的内容还在）。
     * [selectedSecurityId] 是拍照或选图时记一笔页上选着的标的（F20-24）。
     */
    fun start(session: Int, images: List<ScanImage>, selectedSecurityId: Long? = null) {
        if (_state.value.session == session) return
        job?.cancel()
        items = emptyList()
        if (saved.get<Int>(SAVED_SESSION) == session) {
            _state.value = ScanUi(session, ScanPhase.DONE)
            return
        }
        _state.value = ScanUi(session, ScanPhase.READING, total = images.size)
        job = viewModelScope.launch {
            val read = try {
                withContext(dispatcher) { read(images) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 模型或本机库加载不了
                Log.w("Tally", "cannot start recognition", e)
                return@launch fail("识别功能没启动起来，请手动记")
            }
            try {
                library = invest.scanLibrary()
                portfolioNames = invest.snapshot().portfolios.associate { it.portfolio.id to it.portfolio.name }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Tally", "cannot read ledger", e)
                return@launch fail("读取账本失败，返回后再试")
            }
            val drafts = ReviewRules.drafts(read.draftsFrom.map { it.first }, library, selectedSecurityId)
            items = drafts.mapIndexed { i, draft -> Item(i, draft, read.draftsFrom[i].second) }
            val notice = listOfNotNull(
                read.failed.takeIf { it > 0 }?.let { "有 $it 张图读不出来" },
                read.empty.takeIf { it > 0 }?.let { "有 $it 张图里没认出交易记录" },
            ).joinToString("，").ifEmpty { null }
            _state.value = ScanUi(session, ScanPhase.REVIEW, rows = rows(), notice = notice, today = today())
        }
    }

    private fun fail(message: String) = _state.update { it.copy(phase = ScanPhase.REVIEW, message = message) }

    /** 一张张认；某一张出错只算它读取失败。 */
    private suspend fun read(images: List<ScanImage>): Recognised = withContext(dispatcher) {
        val found = mutableListOf<Pair<app.tally.core.invest.scan.RecognizedTrade, Bitmap?>>()
        var failed = 0
        var empty = 0
        engine().use { recognizer ->
            images.forEachIndexed { i, image ->
                ensureActive()
                _state.update { it.copy(current = i + 1) }
                try {
                    val bitmap = image.load()
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    val trades = ScanParser.parse(recognizer.recognize(OcrImage(bitmap.width, bitmap.height, pixels)))
                    if (trades.isEmpty()) empty++
                    trades.forEach { found += it to crop(bitmap, it.source) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Tally", "cannot read image", e)
                    failed++
                } catch (e: OutOfMemoryError) {
                    Log.w("Tally", "image too large", e)
                    failed++
                }
            }
        }
        Recognised(found, failed, empty)
    }

    /** 原图里这一笔占的那一横条，上下各留一点边。 */
    private fun crop(bitmap: Bitmap, source: ScanRect): Bitmap? {
        val margin = (source.bottom - source.top) / 10 + CROP_MARGIN
        val top = (source.top - margin).coerceIn(0, bitmap.height)
        val bottom = (source.bottom + margin).coerceIn(0, bitmap.height)
        if (source.bottom <= source.top || bottom <= top) return null
        return Bitmap.createBitmap(bitmap, 0, top, bitmap.width, bottom - top)
    }

    /** 离开页面：停掉识别，丢掉图和内容。 */
    fun discard() {
        job?.cancel()
        items = emptyList()
        _state.value = ScanUi()
    }

    // ---------- 修改 ----------

    fun setChecked(id: Int, checked: Boolean) = change { list -> list.map { if (it.id == id) it.copy(checked = checked) else it } }

    fun setType(id: Int, type: TradeType) = edit(id) {
        // 分红时手续费和成交价按规则不用（见 ReviewRules），草稿里留着，改回买卖时还在。
        it.copy(type = type)
    }

    fun setQuantity(id: Int, text: String) = edit(id) { it.copy(quantity = text.take(MAX_INPUT)) }

    fun setPrice(id: Int, text: String) = edit(id) { it.copy(price = text.take(MAX_INPUT)) }

    fun setFee(id: Int, text: String) = edit(id) { it.copy(fee = text.take(MAX_INPUT)) }

    fun setDate(id: Int, date: LocalDate) = edit(id) { it.copy(date = date) }

    fun setTime(id: Int, time: LocalTime) = edit(id) { it.copy(time = time) }

    /** 手动对上已有标的：记住（F20-16）。同一张单子上同名同代码、还没定的行一起对上。 */
    fun pickSecurity(id: Int, securityId: Long) {
        editSame(id, { it.undecided() }) { it.copy(security = SecurityPick.Existing(securityId), rememberAlias = true) }
        forgetOthers(id)
    }

    /** 改成记到一个新标的上。 */
    fun newSecurity(id: Int) {
        edit(id) {
            val name = it.recognizedName ?: it.recognizedCode ?: ""
            it.copy(security = SecurityPick.New(null, name, it.recognizedCode), rememberAlias = false)
        }
        forgetOthers(id)
    }

    /** 手动改过一行后，写法相同、记到别处的行不再记住对应：以手动改的为准（F20-24）。 */
    private fun forgetOthers(id: Int) = change { list ->
        val target = list.firstOrNull { it.id == id }?.draft ?: return@change list
        val key = target.aliasText() ?: return@change list
        list.map {
            val other = it.id != id && it.draft.security != target.security && it.draft.aliasText().equals(key, ignoreCase = true)
            if (other) it.copy(draft = it.draft.copy(rememberAlias = false)) else it
        }
    }

    private fun ReviewDraft.aliasText(): String? = recognizedCode ?: recognizedName

    /** 第一次遇到的标的选组合（F20-7）；同名同代码、还没选的行一起选上。 */
    fun pickPortfolio(id: Int, portfolioId: Long) = editSame(id, { it.undecided() }) {
        val pick = it.security as? SecurityPick.New ?: return@editSame it
        it.copy(security = pick.copy(portfolioId = portfolioId))
    }

    fun setNewName(id: Int, name: String) = editSame(id, { it.security is SecurityPick.New }) {
        val pick = it.security as? SecurityPick.New ?: return@editSame it
        it.copy(security = pick.copy(name = name.take(MAX_INPUT)))
    }

    fun setNewCode(id: Int, code: String) = editSame(id, { it.security is SecurityPick.New }) {
        val pick = it.security as? SecurityPick.New ?: return@editSame it
        it.copy(security = pick.copy(code = code.take(MAX_INPUT)))
    }

    private fun ReviewDraft.undecided(): Boolean = security.let { it is SecurityPick.New && it.portfolioId == null }

    private fun edit(id: Int, change: (ReviewDraft) -> ReviewDraft) =
        change { list -> list.map { if (it.id == id) it.copy(draft = change(it.draft)) else it } }

    /** 改这一行，以及认出来的名称代码都一样、且满足 [also] 的行。 */
    private fun editSame(id: Int, also: (ReviewDraft) -> Boolean, change: (ReviewDraft) -> ReviewDraft) = change { list ->
        val target = list.firstOrNull { it.id == id }?.draft ?: return@change list
        val named = target.recognizedName != null || target.recognizedCode != null
        list.map {
            val same = named && it.draft.currency == target.currency &&
                it.draft.recognizedName == target.recognizedName && it.draft.recognizedCode == target.recognizedCode
            if (it.id == id || (same && also(it.draft))) it.copy(draft = change(it.draft)) else it
        }
    }

    private inline fun change(edit: (List<Item>) -> List<Item>) {
        val current = _state.value
        if (current.phase != ScanPhase.REVIEW || current.saving) return
        items = edit(items)
        _state.value = current.copy(rows = rows(), message = null, errorRow = null)
    }

    // ---------- 保存 ----------

    /** 把勾上的行整批存进账本。存的过程中再点不会再写一次。 */
    fun save() {
        val current = _state.value
        if (current.phase != ScanPhase.REVIEW || current.saving) return
        val chosen = current.rows.filter { it.checked }
        if (chosen.isEmpty()) return
        chosen.firstOrNull { it.result.batch == null }?.let {
            return refuse(it.id, it.result.problems.first().message)
        }
        _state.value = current.copy(saving = true, message = null, errorRow = null)
        job = viewModelScope.launch {
            try {
                // 核对期间账本可能在别处记过了：存之前重读一遍，新出现“可能记过”就先停下让用户看。
                library = invest.scanLibrary()
                val fresh = rows()
                val repeated = chosen.firstOrNull { old ->
                    ReviewFlag.POSSIBLE_DUPLICATE !in old.result.flags &&
                        fresh.any { it.id == old.id && ReviewFlag.POSSIBLE_DUPLICATE in it.result.flags }
                }
                if (repeated != null) {
                    _state.update {
                        it.copy(saving = false, rows = fresh, errorRow = repeated.id, message = "账本里刚多了相同的记录，请核对后再保存。")
                    }
                    return@launch
                }
                when (val result = invest.saveBatch(chosen.map { it.result.batch!! })) {
                    is BatchSaveResult.Saved -> {
                        saved[SAVED_SESSION] = current.session
                        items = emptyList()
                        _state.value = ScanUi(current.session, ScanPhase.DONE)
                    }
                    is BatchSaveResult.Rejected -> refuse(chosen[result.index].id, reason(result.reason))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Tally", "cannot save recognised trades", e)
                _state.update { it.copy(saving = false, message = "保存没成功，请再试一次") }
            }
        }
    }

    private fun refuse(id: Int, reason: String) = _state.update { ui ->
        val index = ui.rows.indexOfFirst { it.id == id }
        ui.copy(saving = false, errorRow = id, message = "第 ${index + 1} 笔（${ui.rows[index].title}）：$reason。整批都没有保存。")
    }

    private fun reason(refusal: BatchRefusal): String = when (refusal) {
        is BatchRefusal.Invalid -> refusal.errors.values.first().message
        is BatchRefusal.Oversell -> "卖出超过当时的持仓"
        is BatchRefusal.BadSecurity -> securityMessage(refusal.result)
        BatchRefusal.NoSecurity -> "请选标的"
        BatchRefusal.WrongCurrency -> "组合的币种和图上的不一样"
    }

    // ---------- 显示 ----------

    private fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()

    private fun rows(): List<ScanRowUi> {
        val now = clock()
        val results = ReviewRules.review(items.map { it.draft }, library, now, zone)
        return items.zip(results) { item, result -> row(item, result, now) }
    }

    private fun row(item: Item, result: ReviewRow, now: Long): ScanRowUi {
        val draft = item.draft
        val portfolios = library.portfolios.filter { it.currency == draft.currency }
        val ids = portfolios.map { it.id }.toSet()
        val securities = library.securities.filter { it.portfolioId in ids }
        val pick = draft.security
        val existing = (pick as? SecurityPick.Existing)?.let { p -> securities.firstOrNull { it.id == p.securityId } }
        val name = existing?.name ?: (pick as? SecurityPick.New)?.name
            ?: draft.recognizedName ?: draft.recognizedCode ?: "没认出标的"
        val code = existing?.code ?: (pick as? SecurityPick.New)?.code ?: draft.recognizedCode
        val verb = when (draft.type) {
            TradeType.BUY -> "买"
            TradeType.SELL -> "卖"
            TradeType.DIVIDEND -> "分红"
            TradeType.CASH_DIVIDEND -> "现金分红"
            else -> "？"
        }
        val needsPortfolio = pick is SecurityPick.New && pick.portfolioId == null && portfolios.isNotEmpty()
        val portfolioId = existing?.portfolioId ?: (pick as? SecurityPick.New)?.portfolioId
        return ScanRowUi(
            id = item.id,
            draft = draft,
            result = result,
            checked = item.checked ?: result.checkedByDefault,
            crop = item.crop,
            title = "$verb $name",
            total = result.totalMinor?.takeIf { draft.type != TradeType.DIVIDEND }
                ?.let { InvestFormat.plain(it, draft.currency) } ?: "—",
            detail = detail(draft, result, InvestFormat.isEtf(name, code.orEmpty())),
            timeText = result.occurredAt?.let { InvestFormat.dateTime(it, zone, now) } ?: "没有日期",
            fullTime = result.occurredAt?.let { FULL_TIME.format(Instant.ofEpochMilli(it).atZone(zone)) } ?: "请选",
            tags = tags(result),
            problems = result.problems.mapNotNull {
                when {
                    it.field != ReviewField.PORTFOLIO -> it.message
                    portfolios.isEmpty() -> "先建一个${draft.currency.nameZh}组合"
                    else -> null
                }
            },
            needsPortfolio = needsPortfolio,
            securityLabel = when (pick) {
                is SecurityPick.Existing -> listOfNotNull(name, existing?.code).joinToString(" ")
                is SecurityPick.New -> "新标的"
                SecurityPick.Unpicked -> "请选择"
            },
            securityOptions = securities.map { s ->
                val label = listOfNotNull(s.name, s.code).joinToString(" ")
                ScanOption(s.id, if (portfolios.size > 1) "$label · ${portfolioNames[s.portfolioId].orEmpty()}" else label)
            },
            portfolioName = portfolioId?.let { portfolioNames[it] },
            portfolioOptions = portfolios.map { ScanOption(it.id, portfolioNames[it.id].orEmpty()) },
        )
    }

    private fun detail(draft: ReviewDraft, result: ReviewRow, etf: Boolean): String {
        val qty = (QuantityParser.parse(draft.quantity) as? MoneyResult.Ok)?.value?.let(InvestFormat::quantity) ?: "—"
        if (draft.type == TradeType.DIVIDEND) return "多得 $qty"
        val priceE8 = (PriceParser.parse(result.price) as? MoneyResult.Ok)?.value
        // 常用的小数位放得下就照常显示，放不下时一位不少地显示，核对时看到的就是要存的
        val price = priceE8?.let {
            val usual = InvestFormat.price(it, etf)
            if ((PriceParser.parse(usual.replace(",", "")) as? MoneyResult.Ok)?.value == it) usual else grouped(PriceParser.formatPlain(it))
        } ?: "—"
        val fee = (FeeParser.parse(result.fee) as? MoneyResult.Ok)?.value?.takeIf { it > 0 }
            ?.let { " · 含手续费 ${InvestFormat.plainNoSymbol(it)}" }.orEmpty()
        return "$qty × $price$fee"
    }

    private fun tags(result: ReviewRow): List<String> = listOfNotNull(
        result.onImageName?.let { "图上写的是 $it" },
        "图上没时间".takeIf { result.timeAssumed },
        "手续费按默认".takeIf { result.feeDefaulted },
        "价格是算出来的".takeIf { result.priceComputed },
        "金额对不上".takeIf { result.amountCheck == AmountCheck.MISMATCH },
        "数量对不上".takeIf { ReviewFlag.QUANTITY_DISAGREES in result.flags },
        "可能记过".takeIf { ReviewFlag.POSSIBLE_DUPLICATE in result.flags },
        "早于期初持仓".takeIf { ReviewFlag.BEFORE_OPENING in result.flags },
    )

    private companion object {
        const val SAVED_SESSION = "scanSaved"
        const val CROP_MARGIN = 16
        const val MAX_INPUT = 24
        val FULL_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}
