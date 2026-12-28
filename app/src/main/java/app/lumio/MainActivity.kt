package app.lumio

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
        setContent { LumioApp(vm) }
    }

    override fun onStop() {
        super.onStop()
        if (vm.playing.value != null) vm.engine.player.pause()
    }
}
