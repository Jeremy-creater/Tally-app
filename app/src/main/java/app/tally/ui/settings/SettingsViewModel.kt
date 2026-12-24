package app.tally.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tally.core.money.Currency
import app.tally.core.money.MoneyResult
import app.tally.core.money.RateError
import app.tally.core.money.RateParser
import app.tally.data.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一种外币的汇率输入框。follow 只对 USDT/USDC 有意义：为 true 时跟随美元，不单独存。 */
data class RateField(val text: String = "", val follow: Boolean = true, val error: String? = null)

data class SettingsState(
    val session: Int = -1,
    val loaded: Boolean = false,
    val usd: RateField = RateField(follow = false),
    val usdt: RateField = RateField(),
    val usdc: RateField = RateField(),
    val finished: Boolean = false,
)

/** 汇率页。汇率按 core 的 RateParser 解析，存成“乘以 1,000,000 后的整数”。 */
class SettingsViewModel(
    private val settings: SettingsRepository,
    /** 汇率存好之后做的事：补记因为缺汇率挂着的周期账。 */
    private val onRatesSaved: suspend () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    fun open(session: Int) {
        if (_state.value.session == session) return
        _state.value = SettingsState(session = session)
        viewModelScope.launch {
            val t = settings.rateTable()
            _state.value = SettingsState(
                session = session,
                loaded = true,
                usd = RateField(t.usd?.let(::display).orEmpty(), follow = false),
                usdt = RateField(t.usdt?.let(::display).orEmpty(), follow = t.usdt == null),
                usdc = RateField(t.usdc?.let(::display).orEmpty(), follow = t.usdc == null),
            )
        }
    }

    fun edit(currency: Currency, text: String) = change(currency) { it.copy(text = text, error = null) }

    fun setFollow(currency: Currency, follow: Boolean) = change(currency) { it.copy(follow = follow, error = null) }

    /** 全部填对才保存；美元留空表示不设汇率。有错时逐项显示原因，什么都不存。 */
    fun save() {
        val s = _state.value
        val usd = parse(s.usd, allowEmpty = true)
        val usdt = if (s.usdt.follow) Parsed(null) else parse(s.usdt, allowEmpty = false)
        val usdc = if (s.usdc.follow) Parsed(null) else parse(s.usdc, allowEmpty = false)
        if (usd.error != null || usdt.error != null || usdc.error != null) {
            _state.value = s.copy(
                usd = s.usd.copy(error = usd.error),
                usdt = s.usdt.copy(error = usdt.error),
                usdc = s.usdc.copy(error = usdc.error),
            )
            return
        }
        viewModelScope.launch {
            settings.setRate(Currency.USD, usd.micros)
            settings.setRate(Currency.USDT, usdt.micros)
            settings.setRate(Currency.USDC, usdc.micros)
            onRatesSaved()
            _state.update { it.copy(finished = true) }
        }
    }

    private class Parsed(val micros: Long?, val error: String? = null)

    private fun parse(field: RateField, allowEmpty: Boolean): Parsed {
        if (allowEmpty && field.text.isBlank()) return Parsed(null)
        return when (val r = RateParser.parseRate(field.text)) {
            is MoneyResult.Ok -> Parsed(r.value)
            is MoneyResult.Err -> Parsed(null, rateErrorMessage(r.error))
        }
    }

    private fun change(currency: Currency, f: (RateField) -> RateField) = _state.update {
        when (currency) {
            Currency.USD -> it.copy(usd = f(it.usd))
            Currency.USDT -> it.copy(usdt = f(it.usdt))
            Currency.USDC -> it.copy(usdc = f(it.usdc))
            Currency.CNY -> it
        }
    }

    /** 7_123_400 → "7.1234"（去掉末尾多余的 0）。 */
    private fun display(micros: Long): String = RateParser.formatRate(micros).trimEnd('0').trimEnd('.')
}

/** 汇率输入不合格时的提示（收支账本的汇率页和投资账本的参考汇率共用，两边说法一致）。 */
internal fun rateErrorMessage(e: RateError): String = when (e) {
    RateError.Empty -> "请填写汇率"
    RateError.NotPositive -> "汇率要大于 0"
    RateError.TooManyDecimals -> "最多 6 位小数"
    RateError.NotANumber -> "请输入数字"
    RateError.OverCap -> "汇率太大了"
}
