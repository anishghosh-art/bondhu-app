package `in`.bynq.bondhu.voice

enum class Gender { MALE, FEMALE, UNKNOWN }

/** The facts about one installed TTS voice that we need (copied from android.speech.tts.Voice). */
data class VoiceInfo(
    val name: String,
    val localeTag: String,          // e.g. "bn-IN"
    val quality: Int = 0,           // higher is better
    val requiresNetwork: Boolean = false,
    val installed: Boolean = true,
    val features: Set<String> = emptySet()
) {
    val gender: Gender get() = VoiceGender.guess(this)

    /** Short text for lists: name plus the guessed gender when we have one. */
    fun label(): String = when (gender) {
        Gender.MALE -> "$name (male)"
        Gender.FEMALE -> "$name (female)"
        Gender.UNKNOWN -> name
    }
}

/**
 * Android does not expose a voice's gender. We guess from the name and feature strings and treat
 * everything else as UNKNOWN (never pretend to know).
 *  - "female" / "male" words anywhere in the name or features
 *  - Google voice names such as "bn-in-x-bnf-network": the letter before the dash is f or m
 */
object VoiceGender {
    private val FEMALE_WORD = Regex("(^|[^a-z])female([^a-z]|$)")
    private val MALE_WORD = Regex("(^|[^a-z])male([^a-z]|$)")
    private val GOOGLE_CODE = Regex("-x-[a-z]{2}([fm])(?=-|$)")

    fun guess(v: VoiceInfo): Gender {
        val text = (listOf(v.name) + v.features).joinToString(" ").lowercase()
        if (FEMALE_WORD.containsMatchIn(text)) return Gender.FEMALE
        if (MALE_WORD.containsMatchIn(text)) return Gender.MALE
        val code = GOOGLE_CODE.find(v.name.lowercase())?.groupValues?.get(1)
        return when (code) {
            "f" -> Gender.FEMALE
            "m" -> Gender.MALE
            else -> Gender.UNKNOWN
        }
    }
}

/** The result of picking a voice. [voice] null = keep the engine's default voice. */
data class VoiceChoice(val voice: VoiceInfo?, val genderMatched: Boolean, val overridden: Boolean)

/**
 * One distinct voice persona per Yantra agent. [slot] spreads agents of the same gender over
 * different installed voices when there are several (Sutra gets the 1st male voice, Bondhu the 2nd...).
 */
data class AgentVoiceProfile(
    val wire: String,
    val label: String,
    val gender: Gender,
    val pitch: Float,
    val speechRate: Float,
    val slot: Int
) {
    companion object {
        val SUTRA = AgentVoiceProfile("default", "Sutra", Gender.MALE, pitch = 0.85f, speechRate = 0.94f, slot = 0)   // mature, deep
        val BONDHU = AgentVoiceProfile("bondhu", "Bondhu", Gender.MALE, pitch = 1.06f, speechRate = 1.04f, slot = 1)  // young, friendly
        val KRITI = AgentVoiceProfile("kriti", "Kriti", Gender.FEMALE, pitch = 1.02f, speechRate = 1.00f, slot = 0)   // clear, professional
        val BODHI = AgentVoiceProfile("bodhi", "Bodhi", Gender.MALE, pitch = 1.00f, speechRate = 1.12f, slot = 2)     // energetic

        val ALL = listOf(SUTRA, BONDHU, KRITI, BODHI)

        fun forAgent(wire: String): AgentVoiceProfile = ALL.firstOrNull { it.wire == wire } ?: SUTRA

        private fun sameLocale(a: String, b: String) =
            a.replace('_', '-').equals(b.replace('_', '-'), ignoreCase = true)

        /**
         * Picks the voice for [profile] in [localeTag] from the installed [voices].
         *  1. the user's saved override ([overrideName]), if that voice is still installed;
         *  2. a voice of the wanted gender (best quality first; [slot] picks among several);
         *  3. graceful fallback: a voice of unknown gender, then any other installed voice
         *     (pitch/speed still differ per agent, so personas stay distinguishable);
         *  4. null when the locale has no usable voice (keep the engine default).
         */
        fun choose(
            profile: AgentVoiceProfile,
            voices: List<VoiceInfo>,
            localeTag: String,
            overrideName: String? = null
        ): VoiceChoice {
            val usable = voices
                .filter { it.installed && sameLocale(it.localeTag, localeTag) }
                .sortedWith(compareByDescending<VoiceInfo> { it.quality }.thenBy { it.requiresNetwork }.thenBy { it.name })

            overrideName?.let { name ->
                usable.firstOrNull { it.name == name }?.let {
                    return VoiceChoice(it, genderMatched = it.gender == profile.gender, overridden = true)
                }
            }
            val matching = usable.filter { it.gender == profile.gender }
            if (matching.isNotEmpty()) {
                return VoiceChoice(matching[profile.slot % matching.size], genderMatched = true, overridden = false)
            }
            val unknown = usable.filter { it.gender == Gender.UNKNOWN }
            val fallback = unknown.ifEmpty { usable }
            if (fallback.isNotEmpty()) {
                return VoiceChoice(fallback[profile.slot % fallback.size], genderMatched = false, overridden = false)
            }
            return VoiceChoice(null, genderMatched = false, overridden = false)
        }
    }
}
