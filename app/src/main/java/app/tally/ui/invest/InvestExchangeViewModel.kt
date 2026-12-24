package app.tally.ui.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.invest.CurrencyPair
import app.tally.core.invest.Exchange
import app.tally.core.invest.ExchangeChannels
import app.tally.core.invest.ExchangeDraft
import app.tally.core.invest.ExchangeError
import app.tally.core.invest.ExchangeField
import app.tally.core.invest.ExchangeGroups
import app.tally.core.invest.ExchangeRate
import app.tally.core.invest.ExchangeResult
import app.tally.core.invest.ExchangeSummary
import app.tally.core.invest.ExchangeValidator
import app.tally.core.invest.FeeParser
import app.tally.core.invest.InvestCurrency
import app.tally.core.invest.InvestFormat
import app.tally.core.invest.InvestInputError
import app.tally.core.invest.PairSummary
import app.tally.data.invest.ExchangeSaveResult
import app.tally.data.invest.InvestRepository
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一个币种对的卡片。[amounts] 是花费、拿回（只写发生过的那一边），[average] 是平均价。 */
data class ExchangeCardUi(val title: String, val net: String, val amounts: String, val average: String)

/** 列表里的一笔。 */
data class ExchangeRowUi(val id: Long, val title: String, val sub: String, val paid: String, val got: String)

data class ExchangeMonthUi(val title: String, val count: String, val rows: List<ExchangeRowUi>)

/** 兑换页的内容。[loaded] 为假时还没读完；[failed] 为真时读取出错。 */
data class ExchangeListUi(
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val cards: List<ExchangeCardUi> = emptyList(),
    val months: List<ExchangeMonthUi> = emptyList(),
    /** 用过的渠道，最近的在前。 */
    val channels: List<String> = emptyList(),
    /** 还是“账本外→账本外”（不动现金）的兑换有几笔；大于 0 时页面顶上提示可以一键改。 */
)

/** 金额键盘正在填哪一边。 */
enum class ExchangeSide { FROM, TO }

/** 新增、修改兑换的面板。 */
data class ExchangeFormUi(
    val session: Int = -1,
    /** 改哪一笔；null 是新增。 */
    val editingId: Long? = null,
    val loaded: Boolean = false,
    val from: InvestCurrency = InvestCurrency.CNY,
    val to: InvestCurrency = InvestCurrency.USDT,
    val fromAmount: String = "",
    val toAmount: String = "",
    val occurredAt: Long = 0,
    val timeText: String = "",
    val channel: String = "",
    val note: String = "",
    val side: ExchangeSide = ExchangeSide.FROM,
    val message: String? = null,
    val saving: Boolean = false,
    val confirmDelete: Boolean = false,
    /** 存好或删掉了，面板该关了。放在状态里，写的时候锁了屏，解锁回来也照样关。 */
    val done: Boolean = false,
) {
    val canSave: Boolean get() = loaded && !saving

    fun draft() = ExchangeDraft(from, to, fromAmount, toAmount, occurredAt, channel, note)

    /** “保存后”现金和净转入各变多少（F16-3）；金额还没填全、算不出来时是空的。 */
    val effectLines: List<String>
        get() {
            val x = (ExchangeValidator.validate(draft().copy(occurredAt = 0, channel = ""), 0) as? ExchangeResult.Valid)?.exchange
                ?: return emptyList()
            return when {
                // 人民币是银行卡：不动人民币现金，花掉的人民币算本金
                x.from == InvestCurrency.CNY -> listOf(
                    "${x.to.nameZh}现金 +${InvestFormat.plainE8NoSymbol(x.toE8)}，净转入 +${InvestFormat.plainNoSymbol(x.fromMinor)}（人民币）",
                )
                x.to == InvestCurrency.CNY -> listOf(
                    "${x.from.nameZh}现金 −${InvestFormat.plainNoSymbol(x.fromMinor)}，净转入 −${InvestFormat.plainE8NoSymbol(x.toE8)}（人民币）",
                )
                else -> listOf(
                    "${x.from.nameZh}现金 −${InvestFormat.plainNoSymbol(x.fromMinor)}",
                    "${x.to.nameZh}现金 +${InvestFormat.plainE8NoSymbol(x.toE8)}",
                )
            }
        }

    /** “汇率 1 USDT = 7.197 CNY（自动算）”；金额还没填全、算不出来时数字处是 “—”，两边同一种币时整句没有币种。 */
    val rateText: String
        get() {
            if (from == to) return "汇率 —（自动算）"
            // 只算汇率：时间、渠道不在这里查
            val exchange = (ExchangeValidator.validate(draft().copy(occurredAt = 0, channel = ""), 0) as? ExchangeResult.Valid)?.exchange
            val rate = exchange?.let { ExchangeRate.display(ExchangeRate.of(it)) } ?: "—"
            val pair = CurrencyPair.of(from, to)
            return "汇率 1 ${pair.base.code} = $rate ${pair.quote.code}（自动算）"
        }
}

/**
 * 兑换页（F13）：币种对卡片、按月的列表，和新增、修改、删除用的同一个面板。
 * 数字全部由 core 算（[ExchangeSummary]、[ExchangeRate]），检查交给仓库。保存进行中再点不会再写一笔。
 */
class InvestExchangeViewModel(
    private val invest: InvestRepository,
    private val clock: () -> Long,
    private val zone: ZoneId,
) : ViewModel() {
    private val _list = MutableStateFlow(ExchangeListUi())
    val list: StateFlow<ExchangeListUi> = _list.asStateFlow()

    private val _form = MutableStateFlow(ExchangeFormUi())
    val form: StateFlow<ExchangeFormUi> = _form.asStateFlow()

    private var reading: Job? = null

    /** 重读列表（进页面、改删以后）；先留着旧内容。 */
    fun refresh() {
        reading?.cancel()
        reading = viewModelScope.launch {
            _list.value = try {
                toUi(invest.exchanges())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExchangeListUi(loaded = true, failed = true)
            }
        }
    }

    private fun toUi(all: List<Exchange>): ExchangeListUi {
        val now = clock()
        return ExchangeListUi(
            loaded = true,
            cards = ExchangeSummary.byPair(all).map(::card),
            months = ExchangeGroups.byMonth(all, zone).map { month ->
                ExchangeMonthUi(
                    InvestFormat.monthHeader(month.month),
                    InvestFormat.tradeCount(month.items.size),
                    month.items.map { row(it, now) },
                )
            },
            channels = ExchangeChannels.used(all),
        )
    }

    private fun card(s: PairSummary): ExchangeCardUi {
        val direction = if (s.netBaseE8 < 0) "净换出" else "净换入"
        val net = InvestFormat.plainE8NoSymbol(s.netBaseE8).removePrefix("−")
        val amounts = listOfNotNull(
            s.spentE8.takeIf { it != 0L }?.let { "花费 ${InvestFormat.plainE8(it, s.pair.quote)}" },
            s.receivedE8.takeIf { it != 0L }?.let { "拿回 ${InvestFormat.plainE8(it, s.pair.quote)}" },
        )
        val buy = s.avgBuyE6?.let(ExchangeRate::display)
        val sell = s.avgSellE6?.let(ExchangeRate::display)
        return ExchangeCardUi(
            title = "${s.pair.quote.code} ⇄ ${s.pair.base.code}",
            net = "$direction $net ${s.pair.base.code}",
            amounts = amounts.joinToString(" · "),
            average = if (buy != null && sell != null) "平均买价 $buy · 卖价 $sell" else "平均 ${buy ?: sell}",
        )
    }

    private fun row(e: Exchange, now: Long): ExchangeRowUi {
        val channel = if (e.channel.isEmpty()) "" else " · ${e.channel}"
        return ExchangeRowUi(
            id = e.id,
            title = "${e.from.code} → ${e.to.code}",
            sub = "${InvestFormat.day(e.occurredAt, zone, now)} · 汇率 ${ExchangeRate.display(ExchangeRate.of(e))}$channel",
            paid = "−" + InvestFormat.plainNoSymbol(e.fromMinor),
            got = "+" + InvestFormat.plainE8NoSymbol(e.toE8),
        )
    }

    // ---------- 面板 ----------

    /** 每次打开面板是新的 [session]：清空重填。[id] 不为 null 是改这一笔。 */
    fun open(session: Int, id: Long?) {
        if (_form.value.session == session) return
        val now = clock()
        _form.value = ExchangeFormUi(session = session, editingId = id, loaded = id == null).at(now - Math.floorMod(now, MINUTE_MS))
        if (id == null) return
        viewModelScope.launch {
            try {
                val e = invest.exchanges().firstOrNull { it.id == id }
                update(session) { if (e == null) it.copy(message = "这条兑换记录已经不在了") else it.filled(e) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(session) { it.copy(message = "读取失败，返回后再试") }
            }
        }
    }

    private fun ExchangeFormUi.filled(e: Exchange): ExchangeFormUi = copy(
        loaded = true,
        from = e.from,
        to = e.to,
        fromAmount = FeeParser.formatPlain(e.fromMinor),
        toAmount = ExchangeRate.plainTo(e.toE8),
        channel = e.channel,
        note = e.note,
    ).at(e.occurredAt)

    private fun ExchangeFormUi.at(millis: Long): ExchangeFormUi =
        copy(occurredAt = millis, timeText = InvestFormat.dateTime(millis, zone, clock()))

    private inline fun update(session: Int, change: (ExchangeFormUi) -> ExchangeFormUi) =
        _form.update { if (it.session == session) change(it) else it }

    private inline fun edit(change: (ExchangeFormUi) -> ExchangeFormUi) = _form.update { change(it).copy(message = null) }

    fun focus(side: ExchangeSide) = _form.update { it.copy(side = side) }

    /** 键盘的“下一项”：换出、换入来回切。 */
    fun next() = _form.update {
        it.copy(side = if (it.side == ExchangeSide.FROM) ExchangeSide.TO else ExchangeSide.FROM)
    }

    fun key(label: String) = edit {
        if (it.side == ExchangeSide.FROM) {
            it.copy(fromAmount = typed(it.fromAmount, label))
        } else {
            it.copy(toAmount = typed(it.toAmount, label))
        }
    }

    fun pickCurrency(side: ExchangeSide, currency: InvestCurrency) = edit {
        if (side == ExchangeSide.FROM) it.copy(from = currency) else it.copy(to = currency)
    }

    /** ⇅：两边的币种和金额一起对调。 */
    fun swap() = edit {
        it.copy(from = it.to, to = it.from, fromAmount = it.toAmount, toAmount = it.fromAmount)
    }

    fun setChannel(channel: String) = edit { it.copy(channel = channel) }

    fun setNote(note: String) = edit { it.copy(note = note) }

    /** 换日期，钟点不变。 */
    fun setDate(date: LocalDate) = edit { it.at(date.atTime(localTime()).atZone(zone).toInstant().toEpochMilli()) }

    /** 换钟点，日期不变。 */
    fun setTime(hour: Int, minute: Int) =
        edit { it.at(localDate().atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()) }

    fun localDate(): LocalDate = Instant.ofEpochMilli(_form.value.occurredAt).atZone(zone).toLocalDate()

    fun localTime(): LocalTime = Instant.ofEpochMilli(_form.value.occurredAt).atZone(zone).toLocalTime()

    fun save() {
        val st = _form.value
        if (!st.canSave) return
        _form.value = st.copy(saving = true, message = null)
        viewModelScope.launch {
            val result = try {
                if (st.editingId == null) invest.saveExchange(st.draft()) else invest.updateExchange(st.editingId, st.draft())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(st.session) { it.copy(saving = false, message = "没有保存：这条记录可能已经在别处改过或删掉了，返回后再试") }
                return@launch
            }
            when (result) {
                is ExchangeSaveResult.Saved -> finish(st.session)
                is ExchangeSaveResult.Invalid -> update(st.session) {
                    it.copy(saving = false, message = result.errors.entries.joinToString("\n") { e -> exchangeMessage(e.key, e.value) })
                }
            }
        }
    }

    fun requestDelete() = _form.update {
        if (it.editingId != null && it.canSave) it.copy(confirmDelete = true, message = null) else it
    }

    fun cancelDelete() = _form.update { it.copy(confirmDelete = false) }

    fun confirmDelete() {
        val st = _form.value
        val id = st.editingId ?: return
        if (!st.canSave) return
        _form.value = st.copy(saving = true, confirmDelete = false, message = null)
        viewModelScope.launch {
            try {
                invest.deleteExchange(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update(st.session) { it.copy(saving = false, message = "没有删除：这条记录可能已经不在了，返回后再试") }
                return@launch
            }
            finish(st.session)
        }
    }

    private fun finish(session: Int) {
        refresh()
        update(session) { it.copy(done = true) }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}

/** 兑换校验没过时界面上的话。 */
internal fun exchangeMessage(field: ExchangeField, error: ExchangeError): String = when (error) {
    ExchangeError.NoCurrency -> "请选好换出和换入的币种"
    ExchangeError.SameCurrency -> "换出和换入不能是同一种币"
    is ExchangeError.Input -> {
        val side = if (field == ExchangeField.TO_AMOUNT) "换入" else "换出"
        val decimals = if (field == ExchangeField.TO_AMOUNT) ExchangeRate.TO_SCALE else 2
        when (error.error) {
            InvestInputError.Empty -> "请填${side}金额"
            InvestInputError.NotPositive -> "${side}金额要大于 0"
            InvestInputError.Negative -> "${side}金额不能是负数"
            InvestInputError.TooManyDecimals -> "${side}金额最多 $decimals 位小数"
            InvestInputError.NotANumber -> "${side}金额不是数字"
            InvestInputError.OverCap -> "${side}金额太大了"
        }
    }
    ExchangeError.FutureTime -> "时间不能晚于现在"
    ExchangeError.ChannelTooLong -> "渠道最多 ${ExchangeValidator.MAX_CHANNEL} 字"
    ExchangeError.RateOutOfRange -> "两边金额相差太大"
}
