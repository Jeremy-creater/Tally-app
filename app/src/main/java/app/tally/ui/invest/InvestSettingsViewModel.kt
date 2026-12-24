package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.InvestInputError
import app.tally.core.invest.BaseSwitchPreview
import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.PortfolioRules
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateError
import app.tally.core.money.RateParser
import app.tally.data.invest.BaseSwitchPreviewResult
import app.tally.data.invest.BaseSwitchResult
import app.tally.data.invest.InvestMarketEntity
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.MarketResult
import app.tally.data.invest.PortfolioResult
import app.tally.data.invest.RateResult
import app.tally.data.invest.ScanDefaultsInput
import app.tally.ui.settings.rateErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/** 设置页上的一个组合：名字、币种、目标（万分之一，可空）、有几个标的、颜色。 */
data class PortfolioRowUi(
    val id: Long,
    val name: String,
    val currency: InvestCurrency,
    val targetBp: Int?,
    val securityCount: Int,
    val colorKey: String?,
)

/** 参考汇率的一行：“1 [currency] = [rateE6] / 1e6 本位币”，没填为 null。 */
data class RateRowUi(val currency: InvestCurrency, val rateE6: Long?)

/** 新建（[id] 为 null）或修改组合的编辑页。[target]、[fee] 是输入框里的文字；[fee]、[time] 是图片识别默认值（F20-23）。 */
data class PortfolioEditorUi(
    val id: Long?,
    val name: String,
    val currency: InvestCurrency,
    val target: String,
    val colorKey: String?,
    val fee: String = "",
    val time: LocalTime? = null,
    val message: String? = null,
    val saving: Boolean = false,
    val confirmDelete: Boolean = false,
)

/** 第 [session] 次打开的组合编辑页关掉了；[deleted] 为真表示组合删掉了（或已经不在了）。 */
data class EditorLeft(val session: Int, val deleted: Boolean)

/** 填某个币种参考汇率的对话框。 */
data class RateEditorUi(
    val currency: InvestCurrency,
    val text: String,
    val canClear: Boolean,
    val error: String? = null,
    val saving: Boolean = false,
)

/**
 * 换本位币的界面状态（PRD F14-1）：[chooserOpen] 是选币种的小框，[preview] 是确认框（有值就显示），
 * [working] 为真表示确认后正在写（按钮点不了）。
 */
data class BaseSwitchUi(
    val chooserOpen: Boolean = false,
    val preview: BaseSwitchPreview? = null,
    val working: Boolean = false,
)

/**
 * 投资账本的设置页（PRD F12-10/F12-11，效果图 ⑫ ⑬）：组合的新建、修改、删除、排序；市场；参考汇率；本位币切换（F14-1）。
 * 所有检查都交给仓库（在事务里按 core 规则查），被拒绝时什么都不写，这里只把原因换成中文。
 * 保存进行中再点不会再写一次（L3），被拒绝后可以改了再存（L12）。
 * 读写库的步骤在 [work] 上跑，不在主线程上来回切（状态都放在线程安全的 StateFlow 里）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InvestSettingsViewModel(
    private val invest: InvestRepository,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
    val portfolios: StateFlow<List<PortfolioRowUi>> = invest.portfolios().flatMapLatest { ps ->
        if (ps.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(ps.map { p -> invest.securities(p.id).map { s -> PortfolioRowUi(p.id, p.name, p.currency, p.targetBp, s.size, p.colorKey) } }) {
                it.toList()
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val markets: StateFlow<List<InvestMarketEntity>> =
        invest.markets().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _base = MutableStateFlow<InvestCurrency?>(null)

    /** 本位币；读出来之前是 null。 */
    val base: StateFlow<InvestCurrency?> = _base.asStateFlow()

    private val _rates = MutableStateFlow<List<RateRowUi>>(emptyList())
    val rates: StateFlow<List<RateRowUi>> = _rates.asStateFlow()

    private val _editor = MutableStateFlow<PortfolioEditorUi?>(null)
    val editor: StateFlow<PortfolioEditorUi?> = _editor.asStateFlow()

    private val _rate = MutableStateFlow<RateEditorUi?>(null)
    val rate: StateFlow<RateEditorUi?> = _rate.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)

    /** 调顺序、删市场这类没有自己的框的操作出错时，页面上显示的话。 */
    val message: StateFlow<String?> = _message.asStateFlow()

    /** 换页时收起提示，上一页的错不带过去。 */
    fun clearMessage() {
        _message.value = null
    }

    /** 调顺序一次只做一个，每次按库里当时的位置算（连点“上移”不会按旧位置算两次）。 */
    private val moveLock = Mutex()

    init {
        reloadRates()
    }

    private fun reloadRates() {
        viewModelScope.launch(work) {
            val r = invest.rates()
            _base.value = r.base
            _rates.value = InvestCurrency.entries.filter { it != r.base }.map { RateRowUi(it, r.ratesE6[it]) }
        }
    }

    // ---------- 本位币切换（F14-1） ----------

    private val _baseSwitch = MutableStateFlow(BaseSwitchUi())
    val baseSwitch: StateFlow<BaseSwitchUi> = _baseSwitch.asStateFlow()

    /** 确认后到写完之前为真；写完（成功或出错）都放开，出错后能再点。 */
    private val switching = AtomicBoolean(false)

    fun openBaseChooser() {
        _message.value = null
        _baseSwitch.update { it.copy(chooserOpen = true) }
    }

    fun closeBaseChooser() = _baseSwitch.update { it.copy(chooserOpen = false) }

    /** 在选币种的小框里选了 [target]：选当前本位币什么都不做；选另一个就先算一遍变化，给确认框看。 */
    fun chooseBase(target: InvestCurrency) {
        _baseSwitch.update { it.copy(chooserOpen = false) }
        if (target == _base.value) return
        viewModelScope.launch(work) {
            val result = attempt({ _message.value = BASE_NOT_PREVIEWED }) { invest.previewBaseSwitch(target, zone) } ?: return@launch
            when (result) {
                is BaseSwitchPreviewResult.Preview -> _baseSwitch.update { it.copy(preview = result.model) }
                BaseSwitchPreviewResult.NoOp -> Unit
                is BaseSwitchPreviewResult.Rejected -> _message.value = BASE_NOT_SUPPORTED
            }
        }
    }

    fun cancelBaseSwitch() = _baseSwitch.update { if (it.working) it else it.copy(preview = null) }

    /** 确认框里点“换成……”。连点只写一次；出错时一切不变、提示原因，框关掉，可以重新选再确认。 */
    fun confirmBaseSwitch() {
        val target = _baseSwitch.value.preview?.newBase ?: return
        if (!switching.compareAndSet(false, true)) return
        _message.value = null
        _baseSwitch.update { it.copy(working = true) }
        viewModelScope.launch(work) {
            try {
                val result = attempt({ _message.value = BASE_NOT_SWITCHED }) { invest.switchBaseCurrency(target) }
                if (result is BaseSwitchResult.Rejected) _message.value = BASE_NOT_SUPPORTED
                if (result is BaseSwitchResult.Switched) reloadRates()
            } finally {
                _baseSwitch.update { it.copy(preview = null, working = false) }
                switching.set(false)
            }
        }
    }

    // ---------- 组合 ----------

    private var session = -1
    private val _left = MutableStateFlow<EditorLeft?>(null)

    /** [openPortfolio] 打开的编辑页关掉时给出结果。 */
    val left: StateFlow<EditorLeft?> = _left.asStateFlow()

    /** 组合页的 ✎：打开 [id] 的编辑页。同一个 [session] 只打开一次，锁屏回来时已经填的内容还在。 */
    fun openPortfolio(id: Long, session: Int) {
        if (this.session == session) return
        this.session = session
        editorLoad?.cancel()
        _editor.value = null
        _left.value = null
        viewModelScope.launch(work) {
            val p = attempt({ _left.value = EditorLeft(session, deleted = false) }) {
                invest.portfolios().first().let { all -> all.indexOfFirst { it.id == id } to all }
            } ?: return@launch
            val (at, all) = p
            if (at < 0) {
                _left.value = EditorLeft(session, deleted = true)
            } else {
                val e = all[at]
                editPortfolio(PortfolioRowUi(e.id, e.name, e.currency, e.targetBp, securityCount = 0, colorKey = e.colorKey))
            }
        }
    }

    private fun leave(deleted: Boolean) {
        editorLoad?.cancel()
        _editor.value = null
        _left.value = EditorLeft(session, deleted)
    }

    /** 正在读默认值、还没打开的编辑页；换别的页时取消。 */
    private var editorLoad: Job? = null

    fun newPortfolio() {
        editorLoad?.cancel()
        _editor.value = PortfolioEditorUi(id = null, name = "", currency = _base.value ?: InvestCurrency.CNY, target = "", colorKey = null)
    }

    /** 默认值读出来才打开编辑页：先开空表单的话，读到之前点保存会把填过的值清掉。 */
    fun editPortfolio(row: PortfolioRowUi) {
        editorLoad?.cancel()
        _message.value = null
        editorLoad = viewModelScope.launch(work) {
            val defaults = attempt({ _message.value = NOT_OPENED }) { invest.scanDefaults(row.id) } ?: return@launch
            _editor.value = PortfolioEditorUi(
                id = row.id,
                name = row.name,
                currency = row.currency,
                target = row.targetBp?.let { (it / 100).toString() }.orEmpty(),
                colorKey = row.colorKey,
                fee = defaults.feeMinor?.let(FeeParser::formatPlain).orEmpty(),
                time = defaults.time,
            )
        }
    }

    fun closeEditor() = leave(deleted = false)

    fun editName(name: String) = _editor.update { it?.copy(name = name, message = null) }

    fun editCurrency(currency: InvestCurrency) = _editor.update { it?.copy(currency = currency, message = null) }

    fun editTarget(target: String) = _editor.update { it?.copy(target = target, message = null) }

    fun editColor(colorKey: String?) = _editor.update { it?.copy(colorKey = colorKey) }

    fun editFee(fee: String) = _editor.update { it?.copy(fee = fee, message = null) }

    fun editTime(time: LocalTime?) = _editor.update { it?.copy(time = time, message = null) }

    fun saveEditor() {
        val e = _editor.value ?: return
        if (e.saving) return
        val text = e.target.trim()
        val target: Int? = if (text.isEmpty()) {
            null
        } else {
            text.takeIf { it.length <= 3 && it.all(Char::isDigit) }?.toInt() ?: run {
                _editor.value = e.copy(message = TARGET_RANGE)
                return
            }
        }
        _editor.value = e.copy(saving = true, message = null)
        viewModelScope.launch(work) {
            val r = attempt({ _editor.update { it?.copy(saving = false, message = NOT_SAVED) } }) {
                val scan = ScanDefaultsInput(e.fee, e.time)
                if (e.id == null) {
                    invest.createPortfolio(e.name, e.currency, target, e.colorKey, scan)
                } else {
                    invest.updatePortfolio(e.id, e.name, e.currency, target, e.colorKey, scan)
                }
            } ?: return@launch
            if (r is PortfolioResult.Ok) {
                leave(deleted = false)
            } else {
                _editor.update { it?.copy(saving = false, message = portfolioMessage(r)) }
            }
        }
    }

    /** 点“删除这个组合”：还有标的就直接说为什么不能删；空组合先确认。 */
    fun requestDelete() {
        val e = _editor.value ?: return
        val id = e.id ?: return
        val count = portfolios.value.firstOrNull { it.id == id }?.securityCount ?: 0
        _editor.value = if (count > 0) {
            e.copy(message = portfolioMessage(PortfolioResult.NotEmpty(count)))
        } else {
            e.copy(confirmDelete = true, message = null)
        }
    }

    fun cancelDelete() = _editor.update { it?.copy(confirmDelete = false) }

    fun confirmDelete() {
        val id = _editor.value?.id ?: return
        viewModelScope.launch(work) {
            val result = attempt({ _editor.update { it?.copy(confirmDelete = false, message = NOT_DELETED) } }) {
                invest.deletePortfolio(id)
            } ?: return@launch
            when (val r = result) {
                is PortfolioResult.Ok -> leave(deleted = true)
                else -> _editor.update { it?.copy(confirmDelete = false, message = portfolioMessage(r)) }
            }
        }
    }

    /** 把组合 [id] 往前（负数）或往后挪 [by] 位。 */
    fun moveBy(id: Long, by: Int) {
        viewModelScope.launch(work) {
            moveLock.withLock {
                _message.value = null
                attempt({ _message.value = "顺序没改成，请再试一次" }) {
                    val ids = invest.portfolios().first().map { it.id }
                    val at = ids.indexOf(id)
                    if (at >= 0 && by != 0) invest.movePortfolio(id, at + by)
                }
            }
        }
    }

    // ---------- 市场 ----------

    /** 新建市场；[done] 收到 null 表示成功，否则是提示。 */
    fun addMarket(name: String, done: (String?) -> Unit) {
        viewModelScope.launch {
            val r = attempt({ done(NOT_SAVED) }) { invest.createMarket(name) } ?: return@launch
            done(marketMessage(r))
        }
    }

    fun renameMarket(id: Long, name: String, done: (String?) -> Unit) {
        viewModelScope.launch {
            val r = attempt({ done(NOT_SAVED) }) { invest.renameMarket(id, name) } ?: return@launch
            done(marketMessage(r))
        }
    }

    fun deleteMarket(id: Long) {
        viewModelScope.launch(work) {
            _message.value = null
            attempt({ _message.value = NOT_DELETED }) { invest.deleteMarket(id) }
        }
    }

    // ---------- 参考汇率 ----------

    fun openRate(currency: InvestCurrency) {
        val current = _rates.value.firstOrNull { it.currency == currency }?.rateE6
        _rate.value = RateEditorUi(currency, current?.let(::rateText).orEmpty(), canClear = current != null)
    }

    fun editRate(text: String) = _rate.update { it?.copy(text = text, error = null) }

    fun closeRate() {
        _rate.value = null
    }

    fun saveRate() {
        val e = _rate.value ?: return
        if (e.saving) return
        val micros = when (val p = RateParser.parseRate(e.text.trim())) {
            is MoneyResult.Err -> {
                _rate.value = e.copy(error = rateErrorMessage(p.error))
                return
            }
            is MoneyResult.Ok -> p.value
        }
        _rate.value = e.copy(saving = true, error = null)
        viewModelScope.launch(work) {
            val result = attempt({ _rate.update { it?.copy(saving = false, error = NOT_SAVED) } }) {
                invest.setRate(e.currency, micros)
            } ?: return@launch
            val error = when (result) {
                RateResult.Ok -> null
                RateResult.BaseCurrency -> "本位币不用填汇率"
                RateResult.NotPositive -> rateErrorMessage(RateError.NotPositive)
                RateResult.OverCap -> rateErrorMessage(RateError.OverCap)
            }
            if (error == null) {
                _rate.value = null
                reloadRates()
            } else {
                _rate.update { it?.copy(saving = false, error = error) }
            }
        }
    }

    /** 清掉这个币种的汇率（总览上这个币种的组合会显示缺汇率）。 */
    fun clearRate() {
        val e = _rate.value ?: return
        if (e.saving) return
        _rate.value = e.copy(saving = true)
        viewModelScope.launch(work) {
            attempt({ _rate.update { it?.copy(saving = false, error = "没有清除，请返回后再试") } }) {
                invest.clearRate(e.currency)
            } ?: return@launch
            _rate.value = null
            reloadRates()
        }
    }

    /** 做一次写库的 [block]；出错时调 [failed] 显示提示并返回 null，不让异常把 App 弄崩。取消照常往外抛。 */
    private suspend fun <T : Any> attempt(failed: () -> Unit, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failed()
        null
    }

    private companion object {
        const val TARGET_RANGE = "目标占比 0–100"
        const val NOT_SAVED = "没有保存，请返回后再试"
        const val NOT_DELETED = "没有删除，请返回后再试"
        const val NOT_OPENED = "没能打开这个组合，请再试一次"
        const val BASE_NOT_SWITCHED = "没有换成，本位币和汇率都没动，请再试一次"
        const val BASE_NOT_PREVIEWED = "没能算出换完的样子，什么都没改，请再试一次"
        const val BASE_NOT_SUPPORTED = "本位币只能选人民币或美元"
    }

    private fun portfolioMessage(r: PortfolioResult): String = when (r) {
        is PortfolioResult.Ok -> ""
        PortfolioResult.Blank -> "请填写名字"
        PortfolioResult.TooLong -> "名字最多 ${PortfolioRules.NAME_MAX} 个字"
        PortfolioResult.Duplicate -> "已有同名组合"
        PortfolioResult.OutOfRange -> TARGET_RANGE
        PortfolioResult.HasTrades -> "这个组合里已经有交易，不能改币种。"
        is PortfolioResult.BadFee -> when (r.error) {
            InvestInputError.Negative -> "手续费不能是负数"
            InvestInputError.TooManyDecimals -> "手续费最多 2 位小数"
            InvestInputError.OverCap -> "手续费太大"
            else -> "手续费要填数字"
        }
        is PortfolioResult.NotEmpty -> "组合里还有 ${r.securityCount} 个标的，先把标的删掉或移到别的组合，才能删组合。"
    }

    private fun marketMessage(r: MarketResult): String? = when (r) {
        is MarketResult.Ok -> null
        MarketResult.Blank -> "请填写名称"
        MarketResult.TooLong -> "名称最多 12 个字"
        MarketResult.Duplicate -> "已有同名市场"
    }
}

/** “人民币 CNY”；中文名就是代码的（USDT、USDC）只写代码。 */
internal fun currencyLabel(c: InvestCurrency): String = if (c.nameZh == c.code) c.code else "${c.nameZh} ${c.code}"

/** 汇率显示：去掉末尾多余的 0，但至少两位小数。7_200_000 → "7.20"，140_845 → "0.140845"。 */
internal fun rateText(micros: Long): String {
    val (whole, fraction) = RateParser.formatRate(micros).split('.')
    return "$whole.${fraction.trimEnd('0').padEnd(2, '0')}"
}

/**
 * 编辑组合时，算上正在填的目标（[editingId] 的旧目标不算），所有组合的目标加起来超过 100% 就给提醒（只提醒，照样能存）。
 * 正在填的目标不是 0–100 的整数时按没填算。
 */
internal fun targetsOverHint(editingId: Long?, typed: String, rows: List<PortfolioRowUi>): String? {
    val own = typed.trim().takeIf { it.length <= 3 && it.isNotEmpty() && it.all(Char::isDigit) }?.toInt()?.takeIf { it in 0..100 }
    val all = rows.filter { it.id != editingId }.map { it.targetBp } + own?.let { it * 100 }
    if (!PortfolioRules.targetsOver100(all)) return null
    val percent = all.sumOf { (it ?: 0).toLong() } / 100
    return "所有组合的目标加起来是 $percent%，超过 100% 了。可以照样保存，只是提醒。"
}
