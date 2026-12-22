package dev.frigateviewer.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.frigateviewer.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException

/** Saves a video or picture from the server into the phone's gallery. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val url = inputData.getString("url") ?: return Result.failure()
        val name = inputData.getString("name") ?: return Result.failure()
        return try {
            val uri = save(url, name)
            Result.success(workDataOf("uri" to uri.toString(), "name" to name))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf("error" to (e.message ?: "Download failed"), "name" to name))
        }
    }

    private suspend fun save(url: String, name: String): Uri = withContext(Dispatchers.IO) {
        val image = name.endsWith(".jpg")
        val resolver = applicationContext.contentResolver
        val collection =
            if (image) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val folder = if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
        val target = resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, if (image) "image/jpeg" else "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Frigate")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("Could not create the file")
        try {
            applicationContext.graph.client.newCall(Request.Builder().url(url).build()).await().use { response ->
                if (!response.isSuccessful) throw IOException("The server answered with status ${response.code}")
                val total = response.body.contentLength()
                var done = 0L
                var reported = 0
                resolver.openOutputStream(target)!!.use { out ->
                    val input = response.body.byteStream()
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                        done += count
                        val percent = if (total > 0) (done * 100 / total).toInt() else 0
                        if (percent > reported) {
                            reported = percent
                            setProgress(workDataOf("percent" to percent))
                        }
                    }
                }
                if (done == 0L) throw IOException("The server sent an empty file")
            }
            resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            target
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
    }

    companion object {
        const val TAG = "download"

        fun start(context: Context, url: String, name: String) {
            val safe = name.replace(Regex("""[\\/:*?"<>|]"""), "_")
            val work = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf("url" to url, "name" to safe))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .addTag(TAG)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(url, ExistingWorkPolicy.KEEP, work)
        }
    }
}
