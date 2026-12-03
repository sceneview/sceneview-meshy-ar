package dev.sceneview.samples.meshy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.sceneview.samples.meshy.meshy.MeshyClient
import dev.sceneview.samples.meshy.ui.ArPlacementScreen
import dev.sceneview.samples.meshy.ui.GenerateScreen
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                val generation: GenerationViewModel = viewModel(factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T = GenerationViewModel(
                        MeshyClient(BuildConfig.MESHY_PROXY_URL, BuildConfig.MESHY_APP_TOKEN), cacheDir,
                    ) as T
                })
                val state by generation.state.collectAsStateWithLifecycle()
                var arFile by rememberSaveable { mutableStateOf<String?>(null) }
                BackHandler(enabled = arFile != null) { arFile = null }
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        val path = arFile
                        if (path == null) GenerateScreen(state, generation) { arFile = it.absolutePath }
                        else ArPlacementScreen(File(path)) { arFile = null }
                    }
                }
            }
        }
    }
}
