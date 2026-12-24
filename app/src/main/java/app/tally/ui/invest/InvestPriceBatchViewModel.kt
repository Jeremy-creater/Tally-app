package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.CurrentPrice
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.PriceBatch
import app.tally.core.invest.PriceBatchResult
import app.tally.core.invest.PriceBatchRow
import app.tally.core.invest.TradeDraftValidator
import app.tally.data.invest.InvestRepository
import app.tally.data.invest.PriceBatchWrite
import app.tally.data.invest.SecuritySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一个持仓标的：[lastE8] 是算涨跌用的现在的价（没有是 null），[last] 是名字下面那行字。 */
data class PriceRowUi(val securityId: Long, val name: String, val lastE8: Long?, val last: String)

/** 一个组合和它持仓的标的。 */
data class PriceGroupUi(val name: String, val currency: InvestCurrency, val rows: List<PriceRowUi>)

data class PriceBatchUi(
    val session: Int = -1,
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val groups: List<PriceGroupUi> = emptyList(),
    /** 每一行填的字，按标的 id；没填的没有这一项或是空串。 */
    val texts: Map<Long, String> = emptyMap(),
    /** 键盘正在填哪一行。 */
    val focused: Long? = null,
    /** 按过保存以后标出来的行和原因；改了那一行就不标了。 */
    val errors: Map<Long, String> = emptyMap(),
    val message: String? = null,
    val saving: Boolean = false,
    /** 存好了，页面该关了。 */
    val done: Boolean = false,
    val confirmDiscard: Boolean = false,
) {
    val rows: List<PriceRowUi> get() = groups.flatMap { it.rows }

    val result: PriceBatchResult
        get() = PriceBatch.evaluate(rows.map { PriceBatchRow(it.securityId, it.lastE8, texts[it.securityId].orEmpty()) })

    /** 填了几个（含填得不对的）。 */
    val filled: Int get() = result.filled

    /** 有填的、没有正在写：可以按保存（填得不对时按下去是标出来，不写）。 */
    val canSave: Boolean get() = loaded && !saving && filled > 0
}

/**
 * 批量更新现价（PRD F12-6、F13-12）：只列持仓大于 0 的标的，按组合分块；填了的一次存完，留空的不动，
 * 有一项不合格就一条都不存。保存进行中和存好以后再点不会再写一批。
 */
class InvestPriceBatchViewModel(private val invest: InvestRepository) : ViewModel() {
    private val _state = MutableStateFlow(PriceBatchUi())
    val state: StateFlow<PriceBatchUi> = _state.asStateFlow()

    /** 每次从总览点“去更新”是新的 [session]：清空重填。 */
    fun open(session: Int) {
        if (_state.value.session == session) return
        _state.value = PriceBatchUi(session = session)
        load(session)
    }

    fun retry() {
        val session = _state.value.session
        _state.value = PriceBatchUi(session = session)
        load(session)
    }

    private fun load(session: Int) {
        viewModelScope.launch {
            try {
                val groups = invest.snapshot().portfolios.mapNotNull { p ->
                    val rows = p.securities.filter { it.metrics.position.qtyE8 > 0 }.map(::row)
                    if (rows.isEmpty()) null else PriceGroupUi(p.portfolio.name, p.portfolio.currency, rows)
                }
                update(session) { it.copy(loaded = true, groups = groups, focused = groups.firstOrNull()?.rows?.first()?.securityId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(session) { it.copy(loaded = true, failed = true) }
            }
        }
    }

    private fun row(s: SecuritySnapshot): PriceRowUi {
        val etf = InvestFormat.isEtf(s.security.name, s.security.code.orEmpty())
        val (lastE8, last) = when (val price = s.metrics.price) {
            is CurrentPrice.Entered -> price.priceE8 to "上次 ${InvestFormat.price(price.priceE8, etf)}"
            is CurrentPrice.TradeFallback -> price.priceE8 to "成交价 ${InvestFormat.price(price.priceE8, etf)}"
            CurrentPrice.None -> null to "—"
        }
        return PriceRowUi(s.security.id, s.security.name, lastE8, last)
    }

    private inline fun update(session: Int, change: (PriceBatchUi) -> PriceBatchUi) =
        _state.update { if (it.session == session) change(it) else it }

    fun focus(securityId: Long) = _state.update { it.copy(focused = securityId) }

    /** 键盘的“下一个”：按页面上的顺序往下，到底了回第一个。 */
    fun next() = _state.update {
        val ids = it.rows.map { row -> row.securityId }
        if (ids.isEmpty()) it else it.copy(focused = ids[(ids.indexOf(it.focused) + 1) % ids.size])
    }

    fun key(label: String) = _state.update {
        val id = it.focused
        if (id == null || it.saving) return@update it
        val errors = it.errors - id
        it.copy(
            texts = it.texts + (id to typed(it.texts[id].orEmpty(), label)),
            errors = errors,
            message = if (errors.isEmpty()) null else it.message,
        )
    }

    fun save() {
        val st = _state.value
        if (!st.canSave) return
        val result = st.result
        if (result.errors.isNotEmpty()) {
            _state.value = st.copy(
                errors = result.errors.mapValues { TradeDraftValidator.priceMessage(it.value) },
                // 跳到第一个不对的那行
                focused = st.rows.first { it.securityId in result.errors }.securityId,
                message = "有填得不对的，一个都没有保存",
            )
            return
        }
        _state.value = st.copy(saving = true, errors = emptyMap(), message = null)
        viewModelScope.launch {
            val write = try {
                invest.enterPrices(result.toSave)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(st.session) { it.copy(saving = false, message = "没有保存，返回后再试") }
                return@launch
            }
            update(st.session) {
                when (write) {
                    is PriceBatchWrite.Ok -> it.copy(done = true)
                    is PriceBatchWrite.Rejected -> it.copy(
                        saving = false,
                        focused = write.securityId,
                        message = "没有保存：有标的已经在别处删掉了，返回后再试",
                    )
                }
            }
        }
    }

    /**
     * 返回：正在写时不理；填过东西先问一句，返回 false；什么都没填返回 true，页面直接关。
     */
    fun requestLeave(): Boolean {
        val st = _state.value
        if (st.saving) return false
        if (st.filled == 0) return true
        _state.value = st.copy(confirmDiscard = true)
        return false
    }

    fun cancelDiscard() = _state.update { it.copy(confirmDiscard = false) }
}
