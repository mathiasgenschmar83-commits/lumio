package app.lumio

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import app.lumio.ui.AppVM
import app.lumio.ui.LumioApp

class MainActivity : ComponentActivity() {
    private val vm: AppVM by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyConfigIntent(intent)
        setContent { LumioApp(vm) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyConfigIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        if (vm.playing.value != null) vm.engine.player.pause()
    }

    /**
     * Fernkonfiguration per ADB, ohne Tippen/Login am Geraet, z.B.:
     * adb shell am start -n app.lumio.tv/app.lumio.MainActivity -a app.lumio.CONFIGURE \
     *   --es mode xtream --es server host:port --es user NAME --es pass PASS \
     *   --es tmdb KEY --es omdb KEY --es m3u URL
     * Nur uebergebene Felder werden geaendert; Rest bleibt wie gespeichert.
     */
    private fun applyConfigIntent(i: Intent) {
        if (i.action != "app.lumio.CONFIGURE") return
        val p = vm.prefs
        i.getStringExtra("mode")?.let { p.mode = it }
        i.getStringExtra("server")?.let { p.server = it }
        i.getStringExtra("user")?.let { p.user = it }
        i.getStringExtra("pass")?.let { p.pass = it }
        i.getStringExtra("m3u")?.let { p.m3u = it }
        i.getStringExtra("tmdb")?.let { p.tmdbKey = it }
        i.getStringExtra("omdb")?.let { p.omdbKey = it }
        if (i.hasExtra("reload")) vm.load()
    }
}
