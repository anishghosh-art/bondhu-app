package `in`.bynq.bondhu.ops

import `in`.bynq.bondhu.yantra.YantraException

/** What to tell the owner after a Social Vault approve/reject, and whether the list must be reloaded. */
data class SocialOutcome(val message: String, val refresh: Boolean)

object SocialDecision {

    /** `{"status":"scheduled"}` and friends -> a short sentence. */
    fun successMessage(verb: String, status: String): String = when {
        verb == "reject" -> "Rejected."
        status.isBlank() -> "Approved."
        status == "scheduled" -> "Approved: scheduled."
        status == "running" -> "Approved: posting now."
        status == "done" -> "Approved: posted."
        status == "failed" -> "Approved, but the post failed. Check the Vault."
        else -> "Approved ($status)."
    }

    /**
     * 409 = somebody else decided first (Telegram card / dashboard) or policy refused: refresh cleanly.
     * A lost connection or timeout after the POST may still have gone through (the app never re-sends it): refresh too.
     */
    fun failure(e: Exception): SocialOutcome {
        val ye = e as? YantraException ?: return SocialOutcome("Request failed. List refreshed.", true)
        return when (ye.kind) {
            YantraException.Kind.CONFLICT -> SocialOutcome("${ye.message} List refreshed.", true)
            YantraException.Kind.UNREACHABLE ->
                SocialOutcome("No answer from the server. It may still have gone through: list refreshed.", true)
            YantraException.Kind.AUTH, YantraException.Kind.FORBIDDEN, YantraException.Kind.NOT_CONFIGURED ->
                SocialOutcome(ye.message ?: "Not allowed.", false)
            else -> SocialOutcome("${ye.message ?: "Server error."} List refreshed.", true)
        }
    }
}
