package cz.marek.audioforge

import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Společné součásti aplikace. Pád zapíše do crash.txt a příští spuštění chybu ukáže. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ctx = this
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                crashFile().writeText("AudioForge ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
                    "Čas: ${SimpleDateFormat("d. M. yyyy HH:mm:ss", Locale("cs", "CZ")).format(Date())}\n" +
                    "Zařízení: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                    "Vlákno: ${t.name}\n\n" + e.stackTraceToString().take(60_000))
            }
            previous?.uncaughtException(t, e)
        }
        prefs = Prefs(this)
        db = Db(this)
        Synced.watch()
    }

    companion object {
        lateinit var ctx: App
        lateinit var prefs: Prefs
        lateinit var db: Db
        /** Práce, která má běžet, i když se obrazovka zavře. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val main = Handler(Looper.getMainLooper())
        fun ui(f: () -> Unit) { main.post(f) }
        fun crashFile() = File(ctx.filesDir, "crash.txt")
    }
}
