package `in`.bynq.bondhu.update

import `in`.bynq.bondhu.bench.DownloadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class UpdaterTest {

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun tempFile(content: ByteArray): File = File.createTempFile("bondhu-test", ".apk").apply {
        writeBytes(content)
        deleteOnExit()
    }

    @Test
    fun versionComparison_strictlyGreaterOnly() {
        assertTrue(UpdateLogic.isNewer(12, 11))
        assertFalse(UpdateLogic.isNewer(11, 11))
        assertFalse(UpdateLogic.isNewer(10, 11))
    }

    @Test
    fun sha256Match_isAccepted() {
        val data = "fake apk bytes".toByteArray()
        UpdateLogic.requireSha256(tempFile(data), sha(data).uppercase()) // case-insensitive
    }

    @Test
    fun sha256Mismatch_isRejected() {
        val f = tempFile("real".toByteArray())
        try {
            UpdateLogic.requireSha256(f, sha("tampered".toByteArray()))
            fail("mismatch must be rejected")
        } catch (e: DownloadException) {
            assertTrue(e.message!!.contains("checksum"))
        }
    }

    @Test
    fun missingOrMalformedSha256_isRejected_neverSkipped() {
        val f = tempFile("x".toByteArray())
        for (bad in listOf("", "abc", "z".repeat(64))) {
            try {
                UpdateLogic.requireSha256(f, bad)
                fail("'$bad' must be rejected")
            } catch (_: DownloadException) {
            }
        }
    }

    private val release = """{"tag_name":"bondhu-latest","assets":[
        {"name":"bondhu.apk","size":1234,"browser_download_url":"https://github.com/o/r/releases/download/bondhu-latest/bondhu.apk"},
        {"name":"latest.json","size":10,"browser_download_url":"https://github.com/o/r/releases/download/bondhu-latest/latest.json"}]}"""

    @Test
    fun parse_releaseAndLatestJson() {
        val s = "a".repeat(64)
        assertEquals("https://github.com/o/r/releases/download/bondhu-latest/latest.json", UpdateLogic.latestJsonUrl(release))
        val info = UpdateLogic.parse(release, """{"versionCode":42,"versionName":"0.3.0","apkName":"bondhu.apk","sha256":"$s"}""")
        assertEquals(42, info.versionCode)
        assertEquals("0.3.0", info.versionName)
        assertEquals(1234L, info.apkSizeBytes)
        assertEquals(s, info.sha256)
        assertTrue(info.apkUrl.endsWith("/bondhu.apk"))
    }

    @Test
    fun parse_rejectsHttpLinks_missingApk_andBadSha() {
        val s = "b".repeat(64)
        val insecure = release.replace("https://github.com/o/r/releases/download/bondhu-latest/bondhu.apk", "http://x/bondhu.apk")
        for ((rel, latest) in listOf(
            insecure to """{"versionCode":1,"apkName":"bondhu.apk","sha256":"$s"}""",
            release to """{"versionCode":1,"apkName":"other.apk","sha256":"$s"}""",
            release to """{"versionCode":1,"apkName":"bondhu.apk","sha256":"nothex"}"""
        )) {
            try {
                UpdateLogic.parse(rel, latest)
                fail("should be rejected: $latest")
            } catch (_: DownloadException) {
            }
        }
    }

    @Test
    fun releaseTag_matchesWorkflow() {
        assertEquals("bondhu-latest", Updater.RELEASE_TAG)
        // Unit tests run with the app module as working directory.
        val workflow = File("../.github/workflows/build-apk.yml")
        if (workflow.exists()) assertTrue(workflow.readText().contains("RELEASE_TAG: ${Updater.RELEASE_TAG}"))
    }
}
