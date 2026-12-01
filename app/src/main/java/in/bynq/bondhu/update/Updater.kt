package `in`.bynq.bondhu.update

import `in`.bynq.bondhu.bench.DownloadException
import `in`.bynq.bondhu.bench.HttpDownload
import `in`.bynq.bondhu.BuildConfig
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** What the release says about the newest build. */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkName: String,
    val sha256: String,       // expected SHA-256 of the APK, lowercase hex
    val apkUrl: String,       // where to download the APK
    val apkSizeBytes: Long    // from the GitHub asset list (-1 if unknown)
)

/**
 * Pure helpers (no Android, no network) so they can be unit-tested on the JVM.
 */
object UpdateLogic {

    /** True only when [remoteVersionCode] is strictly greater than the running build. */
    fun isNewer(remoteVersionCode: Int, localVersionCode: Int): Boolean = remoteVersionCode > localVersionCode

    /** A SHA-256 hex string must be exactly 64 hex characters. */
    fun isValidSha256(hex: String): Boolean = hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }

    /** SHA-256 of a stream as lowercase hex. */
    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Throws [DownloadException] unless the file's SHA-256 equals [expectedHex].
     * An empty or malformed expected value is also rejected (never "skip the check").
     */
    fun requireSha256(file: File, expectedHex: String) {
        val expected = expectedHex.trim().lowercase()
        if (!isValidSha256(expected)) throw DownloadException("The release has no valid checksum. Not installing.")
        val actual = file.inputStream().use { sha256Hex(it) }
        if (actual != expected) throw DownloadException("The downloaded file does not match its checksum. Not installing.")
    }

    /**
     * Builds [UpdateInfo] from the GitHub release JSON and the latest.json text.
     * Only https download links are accepted.
     */
    fun parse(releaseJson: String, latestJson: String): UpdateInfo {
        val assets = JSONObject(releaseJson).getJSONArray("assets")
        fun asset(name: String): JSONObject? {
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == name) return a
            }
            return null
        }
        val latest = JSONObject(latestJson)
        val apkName = latest.getString("apkName")
        val apk = asset(apkName) ?: throw DownloadException("The APK is not in the release")
        val apkUrl = apk.optString("browser_download_url")
        if (!apkUrl.startsWith("https://")) throw DownloadException("The APK link is not https")
        val sha = latest.getString("sha256").trim().lowercase()
        if (!isValidSha256(sha)) throw DownloadException("latest.json has no valid sha256")
        return UpdateInfo(
            versionCode = latest.getInt("versionCode"),
            versionName = latest.optString("versionName", "?"),
            apkName = apkName,
            sha256 = sha,
            apkUrl = apkUrl,
            apkSizeBytes = apk.optLong("size", -1L)
        )
    }

    /** The browser_download_url of latest.json inside the release JSON, or null. */
    fun latestJsonUrl(releaseJson: String): String? {
        val assets = JSONObject(releaseJson).getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name") == "latest.json") return a.optString("browser_download_url")
        }
        return null
    }
}

/**
 * In-app update logic. The CI build publishes two files to the GitHub Release "bondhu-latest":
 *   - the APK
 *   - latest.json  {"versionCode":N,"versionName":"x","apkName":"...","sha256":"..."}
 * We read the release, then latest.json, compare versionCode with our own, download the APK,
 * check its SHA-256 and hand it to Android's PackageInstaller. Android always asks the user to
 * confirm the install: that is normal and cannot be skipped.
 *
 * Only GET requests to api.github.com / the release assets are made. No tracking.
 */
object Updater {

    /** Must match the tag in .github/workflows/build-apk.yml. */
    const val RELEASE_TAG = "bondhu-latest"

    // /releases/latest would skip pre-releases, so we always ask for the tag by name.
    private const val RELEASE_URL =
        "https://api.github.com/repos/anishghosh-art/bondhu-app/releases/tags/$RELEASE_TAG"

    /** Reads the release + latest.json. Throws if anything is missing or unreadable. */
    suspend fun fetchLatest(): UpdateInfo {
        val release = HttpDownload.getText(RELEASE_URL, mapOf("Accept" to "application/vnd.github+json"))
        val jsonUrl = UpdateLogic.latestJsonUrl(release) ?: throw DownloadException("latest.json is not in the release")
        return UpdateLogic.parse(release, HttpDownload.getText(jsonUrl))
    }

    /** True if the release is newer than the app that is running now. */
    fun isNewer(info: UpdateInfo): Boolean = UpdateLogic.isNewer(info.versionCode, BuildConfig.VERSION_CODE)

    /**
     * Downloads the APK into the app's cache folder and verifies its SHA-256.
     * Returns the finished file. Deletes the file and throws if the hash does not match.
     */
    suspend fun downloadApk(context: Context, info: UpdateInfo, onProgress: (Long, Long) -> Unit): File {
        val dir = File(context.cacheDir, "update")
        withContext(Dispatchers.IO) {
            // Always start clean: remove old update files (the APK is small, no resume needed).
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() }
        }
        val part = File(dir, info.apkName + ".part")
        val done = File(dir, info.apkName)
        HttpDownload.downloadTo(info.apkUrl, part, info.apkSizeBytes, onProgress)

        withContext(Dispatchers.IO) {
            try {
                UpdateLogic.requireSha256(part, info.sha256)
            } catch (e: DownloadException) {
                part.delete()
                throw e
            }
        }
        withContext(Dispatchers.IO) {
            if (done.exists()) done.delete()
            if (!part.renameTo(done)) throw DownloadException("Could not save the update file")
        }
        return done
    }

    /**
     * Gives the APK to Android's PackageInstaller. Android then sends a result to
     * [InstallResultReceiver]; for the normal case ("please confirm") that receiver opens
     * the system confirmation screen.
     */
    suspend fun install(context: Context, apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apk.length())
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            // Copy the APK into the install session.
            apk.inputStream().use { input ->
                session.openWrite("bondhu-update.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            // The system fills in the result details itself, so the PendingIntent must be MUTABLE
            // (required on Android 12+). The Intent is explicit (names our receiver class), which
            // Android 14+ requires for mutable PendingIntents.
            val intent = Intent(context, InstallResultReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pending.intentSender)
        }
    }
}
