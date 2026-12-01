package `in`.bynq.bondhu.upi

import `in`.bynq.bondhu.yantra.UpiPostResult
import `in`.bynq.bondhu.yantra.YantraApiClient
import `in`.bynq.bondhu.yantra.YantraConfig
import `in`.bynq.bondhu.yantra.YantraException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.OffsetDateTime

/** All names, amounts and reference numbers below are invented test data. */
class UpiParserAndQueueTest {

    private val gpay = "com.google.android.apps.nbu.paisa.user"
    private val phonepe = "com.phonepe.app"
    private val paytm = "net.one97.paytm"
    private val bhim = "in.org.npci.upiapp"
    private val sms = "com.google.android.apps.messaging"
    private val t0 = 1_764_650_000_000L // a fixed instant

    // ------------------------------------------------------------------ parsing

    @Test
    fun gpay_credit() {
        val e = UpiParser.parse(gpay, "₹500 received", "Ramesh Kumar paid you ₹500.00", t0)!!
        assertEquals("credit", e.direction)
        assertEquals(500.0, e.amountInr, 0.0)
        assertEquals("Ramesh Kumar", e.payerOrMerchant)
        assertEquals("GPay", e.upiApp)
    }

    @Test
    fun gpay_debit() {
        val e = UpiParser.parse(gpay, "Payment successful", "You paid ₹1,250.50 to Chai Point", t0)!!
        assertEquals("debit", e.direction)
        assertEquals(1250.5, e.amountInr, 0.0)
        assertEquals("Chai Point", e.payerOrMerchant)
    }

    @Test
    fun phonepe_credit_and_debit() {
        val c = UpiParser.parse(phonepe, "Money received", "Received ₹300 from Sima Das", t0)!!
        assertEquals("credit", c.direction)
        assertEquals("Sima Das", c.payerOrMerchant)
        assertEquals("PhonePe", c.upiApp)
        val d = UpiParser.parse(phonepe, "Payment Successful", "Paid ₹150 to Big Grocery", t0)!!
        assertEquals("debit", d.direction)
        assertEquals(150.0, d.amountInr, 0.0)
        assertEquals("Big Grocery", d.payerOrMerchant)
    }

    @Test
    fun paytm_credit() {
        val e = UpiParser.parse(paytm, "Paytm", "Rs.2,000 received from Anil Roy in your bank account", t0)!!
        assertEquals("credit", e.direction)
        assertEquals(2000.0, e.amountInr, 0.0)
        assertEquals("Anil Roy", e.payerOrMerchant)
        assertEquals("Paytm", e.upiApp)
    }

    @Test
    fun bhim_credit_from_vpa() {
        val e = UpiParser.parse(bhim, "BHIM", "Rs 100.00 credited to your account XXXX1234 from test@upi", t0)!!
        assertEquals("credit", e.direction)
        assertEquals("test@upi", e.payerOrMerchant)
        assertEquals("BHIM", e.upiApp)
    }

    @Test
    fun bankSms_debit_withUtr() {
        val e = UpiParser.parse(
            sms, "AD-TESTBK",
            "Sent Rs.250.00 From Test Bank A/C *1234 To SWIGGY On 01/12/26 Ref 412345678901 Not You? Call 1800",
            t0
        )!!
        assertEquals("debit", e.direction)
        assertEquals(250.0, e.amountInr, 0.0)
        assertEquals("412345678901", e.utr)
        assertEquals("SWIGGY", e.payerOrMerchant)
        assertEquals("Bank", e.upiApp)
    }

    @Test
    fun bankSms_credit_vpa_and_upiRefNo() {
        val e = UpiParser.parse(
            sms, "VM-TESTBK",
            "Money Received - INR 1,200.00 in your A/c XX1234 on 01-12-26 from VPA ramesh@okaxis (UPI Ref No 512345678901)",
            t0
        )!!
        assertEquals("credit", e.direction)
        assertEquals(1200.0, e.amountInr, 0.0)
        assertEquals("ramesh@okaxis", e.payerOrMerchant)
        assertEquals("512345678901", e.utr)
    }

    @Test
    fun bankSms_debitedThenCredited_isDebit() {
        val e = UpiParser.parse(
            sms, "JD-TESTBK",
            "Rs.499.00 debited from A/c XX9999 and credited to shop@ybl. UPI Ref 612345678901",
            t0
        )!!
        assertEquals("debit", e.direction)
        assertEquals("612345678901", e.utr)
    }

    @Test
    fun upiPathStyle_extractsUtrAndName() {
        val e = UpiParser.parse(sms, "AX-TESTBK", "A/c XX12 credited Rs 75.00 Info: UPI/CR/712345678901/RAMESH K/TEST/x", t0)!!
        assertEquals("credit", e.direction)
        assertEquals("712345678901", e.utr)
        assertEquals("RAMESH K", e.payerOrMerchant)
    }

    @Test
    fun ignores_requests_promos_failures_otps_and_reminders() {
        assertNull(UpiParser.parse(gpay, "Payment request", "Ramesh is requesting ₹500", t0))
        assertNull(UpiParser.parse(phonepe, "Offer", "Get ₹100 cashback on your next bill", t0))
        assertNull(UpiParser.parse(paytm, "Payment failed", "Your payment of ₹200 to X failed", t0))
        assertNull(UpiParser.parse(sms, "AD-TESTBK", "123456 is your OTP for Rs.500 txn", t0))
        assertNull(UpiParser.parse(sms, "AD-TESTBK", "Your bill of Rs.500 is due on 5th", t0))
    }

    @Test
    fun ignores_unwatchedApps_and_personalSmsChats() {
        assertNull(UpiParser.parse("com.whatsapp", "Mom", "I paid ₹500 for the gas", t0))
        assertNull(UpiParser.parse(sms, "Friend", "I sent you ₹200 yesterday lol", t0)) // no bank signal
    }

    @Test
    fun eventTs_isMandatoryIso8601WithIstOffset() {
        val e = UpiParser.parse(gpay, "₹1 received", "A paid you ₹1", t0)!!
        assertTrue(e.eventTs.endsWith("+05:30"))
        assertEquals(t0, OffsetDateTime.parse(e.eventTs).toInstant().toEpochMilli())
        val json = e.toJson("Test Phone")
        for (k in listOf("direction", "amount_inr", "payer_or_merchant", "upi_app", "raw_title", "raw_text", "event_ts", "source_device")) {
            assertTrue("missing $k", json.has(k))
        }
        assertFalse("utr must be omitted when unknown", json.has("utr"))
    }

    @Test
    fun localKey_usesUtr_soRepeatsCollapse() {
        val a = UpiParser.parse(sms, "AD-TESTBK", "Rs.10 debited from A/c X1 UPI Ref 812345678901", t0)!!
        val b = UpiParser.parse(sms, "AD-TESTBK", "Rs.10 debited from A/c X1 UPI Ref 812345678901", t0 + 600_000)!!
        assertEquals(a.localKey, b.localKey)
    }

    // ------------------------------------------------------------------ offline queue

    private class MemStore : UpiOutboxStore {
        val rows = linkedMapOf<Long, OutboxItem>()
        private var next = 1L
        override fun insert(localKey: String, payloadJson: String): Boolean {
            if (rows.values.any { it.localKey == localKey }) return false
            rows[next] = OutboxItem(next, localKey, payloadJson, 0); next++; return true
        }
        override fun pending(limit: Int) = rows.values.take(limit)
        override fun delete(id: Long) { rows.remove(id) }
        override fun markAttempt(id: Long) { rows[id]?.let { rows[id] = it.copy(attempts = it.attempts + 1) } }
        override fun count() = rows.size
    }

    private fun payload(i: Int) = JSONObject().put("direction", "credit").put("amount_inr", i.toDouble()).toString()

    @Test
    fun duplicateLocalKey_isNotQueuedTwice() {
        val s = MemStore()
        assertTrue(s.insert("k1", payload(1)))
        assertFalse(s.insert("k1", payload(1)))
        assertEquals(1, s.count())
    }

    @Test
    fun flush_treats201And200AsSynced() = runBlocking {
        val s = MemStore().apply { insert("a", payload(1)); insert("b", payload(2)) }
        val answers = ArrayDeque(listOf(UpiPostResult.RECORDED, UpiPostResult.DUPLICATE))
        val r = UpiOutboxFlusher(s) { answers.removeFirst() }.flush()
        assertEquals(2, r.synced)
        assertEquals(0, r.remaining)
        assertFalse(r.needsRetry)
    }

    @Test
    fun flush_offline_keepsEverything_inOrder_andAsksForRetry() = runBlocking {
        val s = MemStore().apply { insert("a", payload(1)); insert("b", payload(2)); insert("c", payload(3)) }
        var calls = 0
        val r = UpiOutboxFlusher(s) {
            calls++
            if (calls == 2) throw IOException("offline") else UpiPostResult.RECORDED
        }.flush()
        assertEquals(1, r.synced)
        assertTrue(r.needsRetry)
        assertEquals(2, s.count())
        assertEquals(listOf("b", "c"), s.rows.values.map { it.localKey })
        assertEquals(1, s.rows.values.first().attempts)
        // Next run (WorkManager retry) drains the rest.
        val r2 = UpiOutboxFlusher(s) { UpiPostResult.DUPLICATE }.flush()
        assertEquals(2, r2.synced)
        assertEquals(0, s.count())
        assertFalse(r2.needsRetry)
    }

    @Test
    fun flush_dropsPermanentlyBadPayload_butKeepsOnServerErrorAndAuth() = runBlocking {
        val s = MemStore().apply { insert("bad", payload(1)); insert("ok", payload(2)) }
        val r = UpiOutboxFlusher(s) { p ->
            if (p.getDouble("amount_inr") == 1.0) throw YantraException(YantraException.Kind.BAD_REQUEST, "422", 422)
            UpiPostResult.RECORDED
        }.flush()
        assertEquals(1, r.dropped)
        assertEquals(1, r.synced)

        val s2 = MemStore().apply { insert("x", payload(5)) }
        val r2 = UpiOutboxFlusher(s2) { throw YantraException(YantraException.Kind.AUTH, "401", 401) }.flush()
        assertTrue(r2.needsRetry)
        assertTrue(r2.authProblem)
        assertEquals(1, s2.count())

        val s3 = MemStore().apply { insert("y", payload(6)) }
        val r3 = UpiOutboxFlusher(s3) { throw YantraException(YantraException.Kind.SERVER, "503", 503) }.flush()
        assertTrue(r3.needsRetry)
        assertEquals(1, s3.count())
    }

    @Test
    fun endToEnd_queueFlushAgainstFakeServer_201then200() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"status":"recorded","id":7}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"duplicate"}"""))
            val api = YantraApiClient(config = { YantraConfig(primaryUrl = server.url("/").toString().trimEnd('/'), token = "test-token") })
            val event = UpiParser.parse(gpay, "₹42 received", "Test Person paid you ₹42", t0)!!
            val s = MemStore()
            s.insert(event.localKey, event.toJson("Test Phone").toString())
            s.insert("second", event.toJson("Test Phone").toString()) // e.g. a re-post after reinstall
            val r = UpiOutboxFlusher(s) { api.postUpiEvent(it) }.flush()
            assertEquals(2, r.synced)
            assertEquals(0, s.count())
            val sent = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals(42.0, sent.getDouble("amount_inr"), 0.0)
            assertNotNull(sent.getString("event_ts"))
        } finally {
            server.shutdown()
        }
    }
}
