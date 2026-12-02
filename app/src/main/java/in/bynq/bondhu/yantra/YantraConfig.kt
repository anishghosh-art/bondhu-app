package `in`.bynq.bondhu.yantra

/**
 * Everything the app needs to talk to the owner's Yantra server.
 *
 * PUBLIC REPO RULE: there are NO default URLs or tokens anywhere in the code. Every value here is
 * typed by the user in the Yantra Settings screen and stored only in EncryptedSharedPreferences.
 */
data class YantraConfig(
    val primaryUrl: String = "",      // private Tailscale HTTPS address
    val backupUrl: String = "",       // Cloudflare tunnel HTTPS address (behind Cloudflare Access)
    val token: String = "",           // YANTRA_UI_TOKEN
    val cfClientId: String = "",      // CF-Access-Client-Id (sent ONLY to the backup URL)
    val cfClientSecret: String = "",  // CF-Access-Client-Secret (sent ONLY to the backup URL)
    val upiSyncEnabled: Boolean = false,
    val whatsappAssistEnabled: Boolean = false // opt-in, OFF by default
) {
    val hasAnyUrl: Boolean get() = primaryUrl.isNotBlank() || backupUrl.isNotBlank()
    val isConfigured: Boolean get() = hasAnyUrl && token.isNotBlank()

    /** Never print secrets, even by accident (string templates, crash reports, logs). */
    override fun toString(): String =
        "YantraConfig(primary=${if (primaryUrl.isBlank()) "unset" else "set"}, " +
            "backup=${if (backupUrl.isBlank()) "unset" else "set"}, token=${if (token.isBlank()) "unset" else "***"}, " +
            "cfAccess=${if (cfClientId.isBlank()) "unset" else "***"}, upiSync=$upiSyncEnabled, whatsappAssist=$whatsappAssistEnabled)"
}

object UrlRules {
    /**
     * Cleans a user-typed server address. Returns null if it is not a usable https URL.
     * - trims spaces and a trailing slash
     * - https only (tokens must never travel over plain http)
     * - no query string or fragment (we add our own paths)
     */
    fun normalize(raw: String): String? {
        val s = raw.trim().trimEnd('/')
        if (s.isEmpty()) return ""
        if (!s.startsWith("https://", ignoreCase = true)) return null
        val rest = s.substring("https://".length)
        if (rest.isEmpty() || rest.startsWith("/")) return null
        if (s.contains('?') || s.contains('#') || s.contains(' ')) return null
        return "https://" + rest
    }
}
