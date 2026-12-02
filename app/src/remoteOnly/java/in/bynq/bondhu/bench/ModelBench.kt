package `in`.bynq.bondhu.bench

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * remoteOnly flavor: there is NO on-device model runtime in this APK (that is what keeps it small).
 * The screens still compile and run; [run] just reports that the Local-AI flavor is needed.
 * The real implementation lives in src/withLocalAi.
 */
object ModelBench {

    const val LIBRARY_VERSION = "not included (remoteOnly)"
    const val LOCAL_AI_NOTICE = "Install Local-AI flavor to run on-device models"

    suspend fun run(
        context: Context,
        model: ModelInfo,
        modelFile: File,
        useGpu: Boolean,
        onStatus: (String) -> Unit
    ): JSONObject = withContext(Dispatchers.Default) {
        JSONObject()
            .put("modelId", model.id)
            .put("modelFile", model.fileName)
            .put("error", LOCAL_AI_NOTICE)
    }

    /** Free RAM in bytes right now (used for the "model may not fit" warning). */
    fun availableRamBytes(context: Context): Long = try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        info.availMem
    } catch (e: Throwable) {
        -1L
    }
}
