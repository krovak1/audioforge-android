package cz.marek.audioforge

import android.app.Dialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppVM by viewModels()
    private var link: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vm.hashCode()           // vytvořit hned, ne až uvnitř vykreslování
        if (savedInstanceState == null) open(intent)
        enableEdgeToEdge()
        setContent {
            val dark = isDark(vm.theme)
            DisposableEffect(dark) {
                val t = Color.TRANSPARENT
                enableEdgeToEdge(if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t), if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t))
                onDispose {}
            }
            ForgeTheme(vm.theme) { Root(vm) }
        }
    }

    private fun open(i: Intent?) {
        if (i?.getBooleanExtra("player", false) == true) vm.playerOpen = true
        // jen ladicí sestavení: automatická zkouška v emulátoru připojí cloud bez psaní na klávesnici
        if (BuildConfig.DEBUG) i?.getStringExtra("dav")?.split('|')?.let { (u, n, p, dir) ->
            vm.addDav("Zkušební cloud", u, n, p) { if (dir.isNotEmpty()) vm.accounts.firstOrNull()?.let { a -> vm.toggleRoot(a, dir) } }
        }
        if (BuildConfig.DEBUG) i?.getStringExtra("pcloud")?.let { Clouds.pcloudTest = it; vm.openCloud(null) }
        if (BuildConfig.DEBUG) i?.getIntExtra("tab", -1)?.takeIf { it >= 0 }?.let { vm.query = ""; vm.stack.clear(); vm.playerOpen = false; vm.settingsOpen = false; vm.tab = it }
        if (BuildConfig.DEBUG && i?.getBooleanExtra("widget", false) == true) Widgets.main.launch {
            val t = Quick.tiles()
            val box = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF26334D.toInt()) }
            val d = resources.displayMetrics.density
            for ((big, h) in listOf(false to 74, true to 176)) box.addView(Widgets.views(big, t).apply(applicationContext, box),
                LinearLayout.LayoutParams((276 * d).toInt(), (h * d).toInt()).apply { setMargins(10, 20, 10, 20) })
            Dialog(this@MainActivity).apply { setContentView(box); show() }
        }
        if (BuildConfig.DEBUG) i?.getIntExtra("konec", 0)?.takeIf { it > 0 }?.let { Engine.seek(Engine.duration - it * 1000L) }
        if (BuildConfig.DEBUG) i?.getStringExtra("historie")?.let { k -> Clouds.all().firstOrNull { it.type == k }?.let { vm.pickHistory(it) {} } }
        if (BuildConfig.DEBUG && i?.getBooleanExtra("posledni", false) == true) Engine.jump(Engine.queue.size - 1)
        if (BuildConfig.DEBUG && i?.getBooleanExtra("fronta", false) == true) Widgets.main.launch { Share.pullQueue(true) }
        if (BuildConfig.DEBUG && i?.getBooleanExtra("sync", false) == true) History.sync(true)
        if (BuildConfig.DEBUG) i?.getStringExtra("auto")?.let { Car.choose(it, true) }
        if (BuildConfig.DEBUG) i?.getStringExtra("velikost")?.let { vm.pickView(it) }
        if (BuildConfig.DEBUG) i?.getStringExtra("hledat")?.let { vm.query = it }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    override fun onStart() {
        super.onStart()
        // spojení se službou: bez něj by se přehrávání neudrželo na pozadí
        link = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        vm.permission()
        if (Library.ready) History.sync(wait = 60_000)
        Widgets.main.launch { Share.pullQueue() }       // třeba se mezitím hrálo na počítači
    }

    override fun onStop() {
        link?.let { MediaController.releaseFuture(it) }
        link = null
        super.onStop()
    }
}
