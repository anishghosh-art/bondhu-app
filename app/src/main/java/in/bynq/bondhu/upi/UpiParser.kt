package `in`.bynq.bondhu.upi

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One money movement found in a notification. Pure data; no Android types. */
data class UpiEvent(
    val direction: String,          // "credit" | "debit" | "unknown"
    val amountInr: Double,
    val payerOrMerchant: String,
    val upiApp: String,             // "GPay" | "PhonePe" | "Paytm" | "BHIM" | "Bank"
    val utr: String?,
    val rawTitle: String,
    val rawText: String,
    val eventTs: String,            // ISO-8601 with +05:30 offset, from StatusBarNotification.postTime
    val localKey: String            // local de-duplication key (notification updates fire twice)
) {
    fun toJson(sourceDevice: String): JSONObject = JSONObject()
        .put("direction", direction)
        .put("amount_inr", amountInr)
        .put("payer_or_merchant", payerOrMerchant)
        .put("upi_app", upiApp)
        .apply { if (!utr.isNullOrBlank()) put("utr", utr) }
        .put("raw_title", rawTitle)
        .put("raw_text", rawText)
        .put("event_ts", eventTs)
        .put("source_device", sourceDevice)
}

/**
 * Reads GPay / PhonePe / Paytm / BHIM / bank notifications (and bank SMS shown by the SMS app)
 * and turns real transactions into [UpiEvent]s. Promotions, payment REQUESTS, failed payments,
 * OTPs and reminders are ignored.
 *
 * Privacy: this runs only when the user turned UPI Sync ON, only for the packages below, and the
 * result goes only to the user's own Yantra server. Nothing is written to logs.
 */
object UpiParser {

    private val UPI_APPS = mapOf(
        "com.google.android.apps.nbu.paisa.user" to "GPay",
        "com.phonepe.app" to "PhonePe",
        "net.one97.paytm" to "Paytm",
        "in.org.npci.upiapp" to "BHIM"
    )

    /** Bank apps (their own notifications). */
    private val BANK_APPS = setOf(
        "com.sbi.lotusintouch", "com.sbi.SBIFreedomPlus", "com.csam.icici.bank.imobile", "com.snapwork.hdfc",
        "com.hdfcbank.payzapp", "com.axis.mobile", "com.msf.kbank.mobile", "com.bankofbaroda.mconnect",
        "com.fss.pnbone", "com.canarabank.mobility", "com.unionbank.ecommerce.mobile.android", "com.idbibank.abhay_card",
        "com.yesbank", "com.indusind.indie", "com.fedbank.fedmobile", "com.idfcfirstbank.optimus"
    )

    /** SMS apps: bank SMS arrive through these. Only strong bank-style text is accepted from them. */
    private val SMS_APPS = setOf(
        "com.google.android.apps.messaging", "com.android.mms", "com.android.messaging",
        "com.samsung.android.messaging", "com.vivo.message", "com.vivo.sms", "com.coloros.mms",
        "com.miui.mms", "com.oneplus.mms", "com.truecaller"
    )

    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    fun isWatchedPackage(pkg: String): Boolean = pkg in UPI_APPS || pkg in BANK_APPS || pkg in SMS_APPS

    fun appLabel(pkg: String): String = UPI_APPS[pkg] ?: "Bank"

    /** ISO-8601 with the IST offset, e.g. 2026-12-02T03:28:00+05:30. */
    fun isoTimestamp(postTimeMs: Long): String =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(postTimeMs).atZone(IST).toOffsetDateTime())

    private val AMOUNT = Regex("""(?:₹|\brs\.?|\binr)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE)

    private val CREDIT = Regex(
        """\b(paid you|sent you|received|credited|deposited|added to your|refund(?:ed)?)\b|upi/cr/""",
        RegexOption.IGNORE_CASE
    )
    private val DEBIT = Regex(
        """\b(debited|paid|sent|spent|withdrawn|transferred|payment of)\b|upi/dr/""",
        RegexOption.IGNORE_CASE
    )

    /** Not a completed transaction: skip. */
    private val NOISE = Regex(
        """\b(request(?:ed|s)?|requesting|collect request|cashback offer|offer|reward|win|won|due|reminder|failed|declined|pending|otp|expires?|expired|bill is|scratch card|pay now|autopay set)\b""",
        RegexOption.IGNORE_CASE
    )

    private val BANKISH = Regex("""\b(a/c|acct|account|upi|vpa|imps|neft)\b""", RegexOption.IGNORE_CASE)

    private val UTR_PATTERNS = listOf(
        Regex("""upi/(?:cr|dr|p2a|p2m)/([0-9]{10,16})""", RegexOption.IGNORE_CASE),
        Regex(
            """(?:utr|upi\s*ref(?:erence)?|ref(?:erence)?|rrn|txn|transaction)\s*(?:no|number|id)?\.?\s*[:#.\-]?\s*([0-9]{10,16})\b""",
            RegexOption.IGNORE_CASE
        )
    )

    private val PARTY_STOP = """(?=\s+(?:on|via|using|ref|refno|upi|utr|txn|for|at|avl|avail|bal|balance|info|if|not|is|has|was|with|in|your)\b|[.,;:!\n(|]|\s+-|$)"""
    private val FROM = Regex("""\bfrom\s+(.{2,60}?)$PARTY_STOP""", RegexOption.IGNORE_CASE)
    private val TO = Regex("""\bto\s+(.{2,60}?)$PARTY_STOP""", RegexOption.IGNORE_CASE)
    private val PAID_YOU = Regex("""^(.{2,60}?)\s+(?:has\s+)?(?:paid|sent)\s+you\b""", RegexOption.IGNORE_CASE)
    private val UPI_PATH_NAME = Regex("""upi/(?:cr|dr)/[0-9]{6,16}/([^/\n]{2,40})""", RegexOption.IGNORE_CASE)

    /**
     * @return an event, or null if this notification is not a completed money movement.
     */
    fun parse(pkg: String, title: String, text: String, postTimeMs: Long): UpiEvent? {
        if (!isWatchedPackage(pkg)) return null
        val combined = "$title. $text".replace(Regex("\\s+"), " ").trim()
        if (combined.isBlank()) return null
        if (NOISE.containsMatchIn(combined)) return null

        val amount = AMOUNT.find(combined)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: return null
        if (amount <= 0.0) return null

        val direction = direction(combined)
        val utr = UTR_PATTERNS.firstNotNullOfOrNull { it.find(combined)?.groupValues?.get(1) }

        // SMS app: accept only clear bank-style messages, never random chats that mention money.
        if (pkg in SMS_APPS && (direction == "unknown" || !BANKISH.containsMatchIn(combined))) return null
        // A UPI/bank app notification with no direction and no reference is probably an ad.
        if (direction == "unknown" && utr == null) return null

        val party = party(combined, direction)
        val keyBase = if (utr != null) "$pkg|utr|$utr" else "$pkg|$direction|$amount|${combined.hashCode()}|${postTimeMs / 60_000}"
        return UpiEvent(
            direction = direction,
            amountInr = amount,
            payerOrMerchant = party,
            upiApp = appLabel(pkg),
            utr = utr,
            rawTitle = title.take(200),
            rawText = text.take(500),
            eventTs = isoTimestamp(postTimeMs),
            localKey = keyBase
        )
    }

    internal fun direction(s: String): String {
        val c = CREDIT.find(s)
        val d = DEBIT.find(s)
        return when {
            c == null && d == null -> "unknown"
            c == null -> "debit"
            d == null -> "credit"
            // Both words appear ("debited from your a/c ... credited to VPA x"): the first one wins.
            // Same position ("paid you" vs "paid"): credit wins, because "paid you" is the longer match.
            c.range.first <= d.range.first -> "credit"
            else -> "debit"
        }
    }

    internal fun party(s: String, direction: String): String {
        UPI_PATH_NAME.find(s)?.let { return clean(it.groupValues[1]) }
        val candidates = when (direction) {
            "credit" -> listOf(PAID_YOU.find(s.substringAfter(". ", s)), FROM.find(s), PAID_YOU.find(s))
            "debit" -> listOf(TO.find(s))
            else -> listOf(FROM.find(s), TO.find(s))
        }
        for (m in candidates) {
            val name = m?.groupValues?.get(1)?.let(::clean) ?: continue
            if (name.isNotBlank() && !name.matches(Regex("""(?i)^(your|you|a/c|ac|acct|account|the|upi|vpa|bank)\b.*"""))) return name
        }
        return ""
    }

    private fun clean(raw: String): String = raw.trim().trim('-', ':', '.', ',')
        .replace(Regex("""^(?i)vpa\s+"""), "")
        .replace(Regex("\\s+"), " ").trim().take(60)
}
