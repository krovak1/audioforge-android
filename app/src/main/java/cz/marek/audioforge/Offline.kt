package cz.marek.audioforge

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Skladby z cloudu stažené pro poslech bez připojení. */
object Offline {
    private fun dir() = File(App.ctx.filesDir, "offline").apply { mkdirs() }

    fun add(l: List<Track>) {
        val want = l.filter { it.cloud && Library.offline[it.id]?.state != 1 }
        if (want.isEmpty()) { Engine.message = "Všechno už je v telefonu"; return }
        Engine.message = "Stahuje se: ${plural(want.size)}"
        App.scope.launch(Dispatchers.IO) {
            want.forEach { App.db.setOffline(it.id, "", 0, 0) }
            Library.load()
            start()
        }
    }

    fun start() {
        val net = if (App.prefs.bool("wifi_only", true)) NetworkType.UNMETERED else NetworkType.CONNECTED
        WorkManager.getInstance(App.ctx).enqueueUniqueWork("stahovani", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(net).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 20, TimeUnit.SECONDS).build())
    }

    fun remove(l: List<Track>) {
        App.scope.launch(Dispatchers.IO) {
            l.forEach { t -> Library.offline[t.id]?.let { if (it.file.isNotEmpty()) File(it.file).delete() }; App.db.dropOffline(t.id) }
            Library.load()
        }
    }

    fun target(id: String) = File(dir(), Covers.sha(id) + "." + id.substringAfterLast('.', "bin").take(5))
}

class DownloadWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        var bad = 0
        while (!isStopped) {
            val o = App.db.offline().firstOrNull { it.state == 0 } ?: break
            val f = Offline.target(o.id)
            val part = File(f.path + ".part")
            try {
                val have = part.length()
                Clouds.open(o.id, have).use { r ->
                    val more = have > 0 && r.code == 206
                    val body = r.body!!
                    val total = body.contentLength().let { if (it < 0) -1 else it + if (more) have else 0 }
                    java.io.FileOutputStream(part, more).use { out ->
                        val buf = ByteArray(128 * 1024)
                        body.byteStream().use { s ->
                            while (true) {
                                if (isStopped) return@withContext Result.retry()
                                val n = s.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    if (total > 0 && part.length() != total) throw CloudError("Stahování se přerušilo")
                }
                if (App.db.offline().none { it.id == o.id }) { part.delete(); continue }     // mezitím zrušeno
                part.renameTo(f)
                App.db.setOffline(o.id, f.path, 1, f.length())
                bad = 0
            } catch (e: Exception) {
                if (++bad >= 3) return@withContext if (runAttemptCount < 5) Result.retry() else Result.failure()
                if (e is CloudError && e.message?.contains("404") == true) App.db.setOffline(o.id, "", 2, 0)
            }
            Library.load()
        }
        Result.success()
    }
}
