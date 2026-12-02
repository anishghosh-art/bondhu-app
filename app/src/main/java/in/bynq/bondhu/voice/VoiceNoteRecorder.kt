package `in`.bynq.bondhu.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import `in`.bynq.bondhu.bench.FailureLog
import java.io.File

/**
 * Records a voice note as .m4a (AAC in an MP4 container) with MediaRecorder. The file lives in the app's cache
 * folder only until it was uploaded (or discarded); audio is never logged. Main thread only.
 */
class VoiceNoteRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var file: File? = null

    val isRecording: Boolean get() = recorder != null

    /** Starts recording. Returns false (and cleans up) if the microphone could not be opened. */
    fun start(): Boolean {
        if (recorder != null) return true
        val out = File(context.cacheDir, "voice_note.m4a")
        out.delete()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(16_000)
            r.setAudioEncodingBitRate(48_000)
            r.setMaxDuration((VoiceNote.MAX_SECONDS + 3) * 1000) // hard stop even if the app's own timer is late
            r.setOutputFile(out.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            file = out
            true
        } catch (e: Exception) {
            FailureLog.log("VOICE_NOTE_START_FAILED", e.javaClass.simpleName)
            runCatching { r.release() }
            out.delete()
            false
        }
    }

    /** Stops and returns the finished file, or null if the recording was too short or broken. */
    fun stop(): File? {
        val r = recorder ?: return null
        recorder = null
        val out = file
        file = null
        return try {
            r.stop()
            out?.takeIf { it.exists() && it.length() > 0 }
        } catch (e: RuntimeException) {
            // MediaRecorder.stop() throws when nothing was recorded yet.
            FailureLog.log("VOICE_NOTE_STOP_FAILED", e.javaClass.simpleName)
            out?.delete()
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** Throws the recording away (leaving the screen, cancel). */
    fun discard() {
        val r = recorder
        recorder = null
        val out = file
        file = null
        if (r != null) {
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        out?.delete()
    }
}
