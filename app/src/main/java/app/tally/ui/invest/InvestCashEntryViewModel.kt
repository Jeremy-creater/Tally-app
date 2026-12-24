package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.CashDraft
import app.tally.core.invest.CashEffects
import app.tally.core.invest.CashEntry
import app.tally.core.invest.CashError
import app.tally.core.invest.CashField
import app.tally.core.invest.CashKind
import app.tally.core.invest.CashResult
import app.tally.core.invest.CashValidator
import app.tally.core.invest.ExchangeRate
import app.tally.core.invest.ExchangeValidator
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.InvestInputError
import app.tally.data.invest.CashSaveResult
import app.tally.data.invest.InvestRepository
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 记一笔资金（转入、转出、期初资金）的页面内容（F16-2）。 */
data class CashFormUi(
    val session: Int = -1,
    /** 改哪一条；null 是新记。 */
    val editingId: Long? = null,
    val loaded: Boolean = false,
    val kind: CashKind = CashKind.IN,
    val currency: InvestCurrency = InvestCurrency.CNY,
    val amount: String = "",
    val occurredAt: Long = 0,
    val timeText: String = "",
    val channel: String = "",
    val note: String = "",
    val message: String? = null,
    val saving: Boolean = false,
    val confirmDelete: Boolean = false,
    val done: Boolean = false,
    /** 库里现有的全部资金记录，“保存后”提示拿它算（同币种只认最新一条期初）。 */
    val existing: List<CashEntry> = emptyList(),
) {
    val canSave: Boolean get() = loaded && !saving

    fun draft() = CashDraft(kind, currency, amount, occurredAt, channel, note)

    /** “保存后”会发生什么：按库里已有的记录算（同币种只认最新一条期初）；金额还没填好时是空的。 */
    val effectLine: String?
        get() {
            val entry = (CashValidator.validate(draft().copy(channel = ""), Long.MAX_VALUE) as? CashResult.Valid)?.entry ?: return null
            val effect = try {
                CashEffects.of(existing, editingId, entry)
            } catch (e: ArithmeticException) {
                return null
            }
            if (!effect.counts) return "这条期初资金比同币种已有的期初资金更早，保存后不计入现金和净转入"
            val name = currency.nameZh
            val cashPart = "${name}现金 ${signed(effect.cashDeltaE8)}，净转入 ${signed(effect.principalDeltaE8)}"
            if (kind != CashKind.OPENING) return cashPart
            return cashPart + if (effect.supersedesOlder) "（期初资金算本金，同币种更早的期初资金不再计入）" else "（期初资金算本金）"
        }

    private fun signed(e8: Long): String = (if (e8 < 0) "−" else "+") + InvestFormat.plainE8NoSymbol(Math.abs(e8))
}

/** 记一笔资金：校验和保存交给仓库（[CashValidator]），保存进行中再点不会再写一条。 */
class InvestCashEntryViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _form = MutableStateFlow(CashFormUi())
    val form: StateFlow<CashFormUi> = _form.asStateFlow()

    /** 每次打开是新的 [session]：清空重填。[id] 不为 null 是改这一条。[currency] 是新记时先选的币种。 */
    fun open(session: Int, id: Long?, currency: InvestCurrency = InvestCurrency.CNY) {
        if (_form.value.session == session) return
        val now = clock()
        _form.value = CashFormUi(session = session, editingId = id, loaded = id == null, currency = currency).at(now - Math.floorMod(now, MINUTE_MS))
        viewModelScope.launch {
            try {
                val all = invest.cashEntries()
                update(session) { it.copy(existing = all) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 读不到现有记录时提示按“没有别的记录”算，保存时仓库仍会重新校验
            }
        }
        if (id == null) return
        viewModelScope.launch {
            try {
                val e = invest.cashEntry(id)
                update(session) { if (e == null) it.copy(message = "这条资金记录已经不在了") else it.filled(e) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(session) { it.copy(message = "读取失败，返回后再试") }
            }
        }
    }

    private fun CashFormUi.filled(e: CashEntry): CashFormUi = copy(
        loaded = true,
        kind = e.kind,
        currency = e.currency,
        amount = ExchangeRate.plainTo(e.amountE8),
        channel = e.channel,
        note = e.note,
    ).at(e.occurredAt)

    private fun CashFormUi.at(millis: Long): CashFormUi = copy(occurredAt = millis, timeText = InvestFormat.dateTime(millis, zone, clock()))

    private inline fun update(session: Int, change: (CashFormUi) -> CashFormUi) = _form.update { if (it.session == session) change(it) else it }

    private inline fun edit(change: (CashFormUi) -> CashFormUi) = _form.update { change(it).copy(message = null) }

    fun pickKind(kind: CashKind) = edit { it.copy(kind = kind) }

    fun pickCurrency(currency: InvestCurrency) = edit { it.copy(currency = currency) }

    fun setAmount(text: String) = edit { it.copy(amount = text) }

    fun setChannel(channel: String) = edit { it.copy(channel = channel) }

    fun setNote(note: String) = edit { it.copy(note = note) }

    fun setDate(date: LocalDate) = edit { it.at(date.atTime(localTime()).atZone(zone).toInstant().toEpochMilli()) }

    fun setTime(hour: Int, minute: Int) = edit { it.at(localDate().atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()) }

    fun localDate(): LocalDate = Instant.ofEpochMilli(_form.value.occurredAt).atZone(zone).toLocalDate()

    fun localTime(): LocalTime = Instant.ofEpochMilli(_form.value.occurredAt).atZone(zone).toLocalTime()

    fun save() {
        val st = _form.value
        if (!st.canSave) return
        _form.value = st.copy(saving = true, message = null)
        viewModelScope.launch {
            val result = try {
                if (st.editingId == null) invest.saveCash(st.draft()) else invest.updateCash(st.editingId, st.draft())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(st.session) { it.copy(saving = false, message = "没有保存：这条记录可能已经在别处改过或删掉了，返回后再试") }
                return@launch
            }
            when (result) {
                is CashSaveResult.Saved -> update(st.session) { it.copy(done = true) }
                is CashSaveResult.Invalid -> update(st.session) {
                    it.copy(saving = false, message = result.errors.entries.joinToString("\n") { e -> cashMessage(e.key, e.value) })
                }
            }
        }
    }

    fun requestDelete() = _form.update { if (it.editingId != null && it.canSave) it.copy(confirmDelete = true, message = null) else it }

    fun cancelDelete() = _form.update { it.copy(confirmDelete = false) }

    fun confirmDelete() {
        val st = _form.value
        val id = st.editingId ?: return
        if (!st.canSave) return
        _form.value = st.copy(saving = true, confirmDelete = false, message = null)
        viewModelScope.launch {
            try {
                invest.deleteCash(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(st.session) { it.copy(saving = false, message = "没有删除：这条记录可能已经不在了，返回后再试") }
                return@launch
            }
            update(st.session) { it.copy(done = true) }
        }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}

/** 资金校验没过时界面上的话。 */
internal fun cashMessage(field: CashField, error: CashError): String = when (error) {
    CashError.NoCurrency -> "请选好币种"
    is CashError.Input -> when (error.error) {
        InvestInputError.Empty -> "请填金额"
        InvestInputError.NotPositive -> "金额要大于 0"
        InvestInputError.Negative -> "金额不能是负数"
        InvestInputError.TooManyDecimals -> "金额最多 ${ExchangeRate.TO_SCALE} 位小数"
        InvestInputError.NotANumber -> "金额不是数字"
        InvestInputError.OverCap -> "金额太大了"
    }
    CashError.FutureTime -> "时间不能晚于现在"
    CashError.ChannelTooLong -> "渠道最多 ${ExchangeValidator.MAX_CHANNEL} 字"
}
