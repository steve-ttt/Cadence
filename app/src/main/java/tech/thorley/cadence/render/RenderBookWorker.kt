package tech.thorley.cadence.render

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import tech.thorley.cadence.CadenceApp

class RenderBookWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return Result.failure()
        val providerId = inputData.getString(KEY_PROVIDER_ID) ?: tech.thorley.cadence.tts.OnDeviceKokoroTtsProvider.ID
        val modelId = inputData.getString(KEY_MODEL_ID) ?: ""
        val voiceId = inputData.getString(KEY_VOICE_ID) ?: "Kore"
        val force = inputData.getBoolean(KEY_FORCE, false)
        val useFlex = inputData.getBoolean(KEY_USE_FLEX, false)
        val chapterArray = inputData.getIntArray(KEY_CHAPTERS)
        val chapterIndices = chapterArray?.toList()?.takeIf { it.isNotEmpty() }

        val app = applicationContext as CadenceApp
        val provider = app.registry.get(providerId) ?: return Result.failure(
            workDataOf(KEY_ERROR to "Unknown provider: $providerId")
        )

        ensureChannel()
        runCatching { setForeground(createForegroundInfo("Starting render...", 0, 1)) }

        return try {
            val renderer = BookRenderer(app.storage, app.audioCodec)
            renderer.render(
                bookId = bookId,
                provider = provider,
                model = modelId,
                voice = voiceId,
                chapterIndices = chapterIndices,
                force = force,
                useFlex = useFlex
            ) { completed, total, title ->
                setProgressAsync(
                    workDataOf(
                        KEY_PROGRESS_DONE to completed,
                        KEY_PROGRESS_TOTAL to total,
                        KEY_PROGRESS_TITLE to title
                    )
                )
                runCatching {
                    setForegroundAsync(createForegroundInfo("Rendering: $title", completed, total))
                }
            }
            Result.success()
        } catch (e: Exception) {
            Result.failure(workDataOf(KEY_ERROR to (e.message ?: "Render failed")))
        }
    }

    private fun ensureChannel() {
        val mgr = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Cadence Chapter Rendering",
            NotificationManager.IMPORTANCE_LOW
        )
        mgr.createNotificationChannel(channel)
    }

    private fun createForegroundInfo(text: String, done: Int, total: Int): ForegroundInfo {
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Cadence")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setProgress(total.coerceAtLeast(1), done.coerceAtLeast(0), total <= 0)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notif)
        }
    }

    companion object {
        const val CHANNEL_ID = "cadence_render"
        const val NOTIFICATION_ID = 1042
        const val KEY_BOOK_ID = "book_id"
        const val KEY_PROVIDER_ID = "provider_id"
        const val KEY_MODEL_ID = "model_id"
        const val KEY_VOICE_ID = "voice_id"
        const val KEY_FORCE = "force"
        const val KEY_USE_FLEX = "use_flex"
        const val KEY_CHAPTERS = "chapters"
        const val KEY_PROGRESS_DONE = "done"
        const val KEY_PROGRESS_TOTAL = "total"
        const val KEY_PROGRESS_TITLE = "title"
        const val KEY_ERROR = "error"

        fun buildRequest(
            bookId: String,
            providerId: String,
            modelId: String,
            voiceId: String,
            chapterIndices: List<Int>? = null,
            force: Boolean = false,
            useFlex: Boolean = false
        ): OneTimeWorkRequest {
            val data = Data.Builder()
                .putString(KEY_BOOK_ID, bookId)
                .putString(KEY_PROVIDER_ID, providerId)
                .putString(KEY_MODEL_ID, modelId)
                .putString(KEY_VOICE_ID, voiceId)
                .putBoolean(KEY_FORCE, force)
                .putBoolean(KEY_USE_FLEX, useFlex)
                .apply {
                    if (chapterIndices != null) putIntArray(KEY_CHAPTERS, chapterIndices.toIntArray())
                }
                .build()
            return OneTimeWorkRequestBuilder<RenderBookWorker>()
                .setInputData(data)
                .addTag("render_$bookId")
                .build()
        }
    }
}
