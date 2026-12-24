package app.tally.core.notify

import app.tally.core.entry.EntryType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/** 一笔付款是从哪里看到的。 */
enum class SeenChannel { NOTIFICATION, SUCCESS_PAGE, BILL_DETAIL }

/**
 * 看到一次付款。[paidAt] 是付款时间：通知用 [NotificationIdentity.effectiveTime]，
 * 账单详情页用页面上的支付时间，成功页用读到它的时间。
 */
data class Observation(
    val channel: SeenChannel,
    val app: String,
    val type: EntryType,
    val cents: Long,
    val merchant: String,
    val paidAt: Long,
)

/** 某一笔在某个渠道上被看到的记录；[lastSeen] 是同一页最后一次看到的时间。 */
@Serializable
data class Sighting(val channel: SeenChannel, val app: String, val merchant: String, val paidAt: Long, val lastSeen: Long)

/** 记住的一笔付款。[link] 是调用方给的关联号（对应哪条待确认或账目），每个渠道最多一条记录。 */
@Serializable
data class SeenPayment(val type: EntryType, val cents: Long, val link: String, val sightings: List<Sighting>) {
    init {
        require(sightings.isNotEmpty())
    }
}

sealed interface SeenDecision {
    /** 新的一笔。[seenEarlierToday]：今天已经见过一模一样的成功页（应用、收支、金额、商户），只能进待确认。 */
    data class New(val payment: SeenPayment, val seenEarlierToday: Boolean) : SeenDecision

    /** 和另一个渠道记过的是同一笔。 */
    data class Paired(val payment: SeenPayment) : SeenDecision

    /** 同一个页面又看到了一次。 */
    data class Same(val payment: SeenPayment) : SeenDecision

    /** 账单太旧：开启读屏之前付的，或超出了记忆保留的范围。 */
    data object Ignored : SeenDecision
}

data class SeenResult(val memory: ScreenMemory, val decision: SeenDecision)

/**
 * 读屏和通知共用的“见过哪些付款”（PRD F10-18、F10-19、F10-24、F10-25）。
 * 通知自身的重复由调用方先用 [NotificationIdentity] 挡掉，这里每条通知都当作一次新的观测。
 * [evictedUpTo]：因为条数超限被挤掉的最晚付款时间，不晚于它的账单不再记。
 */
@Serializable
data class ScreenMemory(val payments: List<SeenPayment> = emptyList(), val evictedUpTo: Long = Long.MIN_VALUE) {

    /**
     * [link] 只在结论是新的一笔时记下来；配对或重复时返回的 payment 带着原来的关联号。
     * [enabledAt] 是开启读屏的时间，只用来过滤账单详情页。结论是忽略时记忆原样返回。
     */
    fun observe(observation: Observation, now: Long, link: String, zone: ZoneId, enabledAt: Long): SeenResult {
        val kept = payments.filter { it.latestPaidAt() >= now - KEEP_MILLIS }
        val sighting = with(observation) { Sighting(channel, app, merchant, paidAt, paidAt) }

        samePage(kept, observation)?.let { index ->
            val seen = kept[index].seenAgain(observation)
            return SeenResult(copy(payments = kept.replaced(index, seen)), SeenDecision.Same(seen))
        }
        if (observation.channel == SeenChannel.BILL_DETAIL && tooOld(observation.paidAt, now, enabledAt)) {
            return SeenResult(this, SeenDecision.Ignored)
        }
        partner(kept, observation)?.let { index ->
            val paired = kept[index].copy(sightings = kept[index].sightings + sighting)
            return SeenResult(copy(payments = kept.replaced(index, paired)), SeenDecision.Paired(paired))
        }
        val payment = SeenPayment(observation.type, observation.cents, link, listOf(sighting))
        val decision = SeenDecision.New(payment, identicalToday(kept, observation, zone))
        return SeenResult(capped(kept + payment), decision)
    }

    fun encode(): String = Json.encodeToString(this)

    /** 这次看到的就是记过的那个页面：返回它在 [kept] 里的位置。 */
    private fun samePage(kept: List<SeenPayment>, seen: Observation): Int? = when (seen.channel) {
        SeenChannel.NOTIFICATION -> null
        SeenChannel.BILL_DETAIL -> kept.indexOfFirst { payment ->
            val detail = payment.sighting(SeenChannel.BILL_DETAIL)
            payment.cents == seen.cents && detail?.app == seen.app && detail.paidAt == seen.paidAt
        }.takeIf { it >= 0 }
        SeenChannel.SUCCESS_PAGE -> kept.indices.filter { index ->
            val page = kept[index].sighting(SeenChannel.SUCCESS_PAGE)
            kept[index].type == seen.type && kept[index].cents == seen.cents && page?.app == seen.app &&
                sameMerchant(page.merchant, seen.merchant) &&
                abs(seen.paidAt - page.lastSeen) <= SAME_PAGE_MILLIS
        }.maxByOrNull { kept[it].sighting(SeenChannel.SUCCESS_PAGE)!!.lastSeen }
    }

    private fun sameMerchant(one: String, other: String): Boolean = one == other || one.isEmpty() || other.isEmpty()

    private fun SeenPayment.seenAgain(seen: Observation): SeenPayment = copy(
        sightings = sightings.map {
            if (it.channel != seen.channel) {
                it
            } else {
                it.copy(merchant = it.merchant.ifEmpty { seen.merchant }, lastSeen = maxOf(it.lastSeen, seen.paidAt))
            }
        },
    )

    private fun tooOld(paidAt: Long, now: Long, enabledAt: Long): Boolean =
        // 页面上的支付时间只到秒，开启时间也按秒比
        paidAt < enabledAt - enabledAt.mod(1000L) || paidAt < now - KEEP_MILLIS || paidAt <= evictedUpTo

    /** 一对一：类型和金额相同、还没有这个渠道、付款时间相差 5 分钟内的里面最近的一笔；微信和支付宝不互配。 */
    private fun partner(kept: List<SeenPayment>, seen: Observation): Int? = kept.indices
        .filter { kept[it].type == seen.type && kept[it].cents == seen.cents && kept[it].sighting(seen.channel) == null }
        .filterNot { index -> kept[index].sightings.any { rivals(it.app, seen.app) } }
        .map { index -> index to kept[index].sightings.minOf { abs(it.paidAt - seen.paidAt) } }
        .filter { (_, gap) -> gap <= PossibleDuplicate.WINDOW_MILLIS }
        .minByOrNull { (_, gap) -> gap }
        ?.first

    private fun rivals(one: String, other: String): Boolean =
        setOf(one, other) == setOf(NotificationRules.WECHAT, NotificationRules.ALIPAY)

    private fun identicalToday(kept: List<SeenPayment>, seen: Observation, zone: ZoneId): Boolean {
        if (seen.channel != SeenChannel.SUCCESS_PAGE) return false
        fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val today = day(seen.paidAt)
        return kept.any { payment ->
            val page = payment.sighting(SeenChannel.SUCCESS_PAGE)
            page != null && payment.type == seen.type && payment.cents == seen.cents &&
                page.app == seen.app && page.merchant == seen.merchant && day(page.lastSeen) == today
        }
    }

    /** 超过条数上限时挤掉付款时间最早的，并记下挤到了哪个时间。 */
    private fun capped(all: List<SeenPayment>): ScreenMemory {
        if (all.size <= MAX_PAYMENTS) return copy(payments = all)
        val dropped = all.indices.sortedBy { all[it].latestPaidAt() }.take(all.size - MAX_PAYMENTS).toSet()
        return ScreenMemory(
            payments = all.filterIndexed { index, _ -> index !in dropped },
            evictedUpTo = maxOf(evictedUpTo, dropped.maxOf { all[it].latestPaidAt() }),
        )
    }

    private fun SeenPayment.sighting(channel: SeenChannel): Sighting? = sightings.firstOrNull { it.channel == channel }

    private fun SeenPayment.latestPaidAt(): Long = sightings.maxOf { it.paidAt }

    private fun List<SeenPayment>.replaced(index: Int, payment: SeenPayment): List<SeenPayment> =
        toMutableList().also { it[index] = payment }

    companion object {
        private const val SAME_PAGE_MILLIS = 2L * 60 * 1000
        private const val KEEP_MILLIS = 90L * 24 * 60 * 60 * 1000
        private const val MAX_PAYMENTS = 1000

        /** 存的内容读不出来时当作空记忆。 */
        fun decode(stored: String): ScreenMemory = try {
            Json.decodeFromString(serializer(), stored)
        } catch (_: IllegalArgumentException) {
            // SerializationException 是它的子类
            ScreenMemory()
        }
    }
}
