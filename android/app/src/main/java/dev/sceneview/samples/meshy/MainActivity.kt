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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.sceneview.meshy.MeshyClient
import dev.sceneview.samples.meshy.ui.ArPlacementScreen
import dev.sceneview.samples.meshy.ui.GenerateScreen
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            ) {
                val generation: GenerationViewModel =
                    viewModel(factory = GenerationFactory(cacheDir))
                SampleContent(generation)
            }
        }
    }
}

private class GenerationFactory(private val cacheDir: File) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val client =
            MeshyClient(
                baseUrl = BuildConfig.MESHY_PROXY_URL,
                headers = mapOf("X-App-Token" to BuildConfig.MESHY_APP_TOKEN),
            )
        return GenerationViewModel(client = client, cacheDir = cacheDir) as T
    }
}

@Composable
private fun SampleContent(generation: GenerationViewModel) {
    val state by generation.state.collectAsStateWithLifecycle()
    var arFile by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = arFile != null) { arFile = null }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            val path = arFile
            if (path == null) {
                GenerateScreen(
                    state = state,
                    viewModel = generation,
                    onPlace = { arFile = it.absolutePath },
                )
            } else {
                ArPlacementScreen(file = File(path), onBack = { arFile = null })
            }
        }
    }
}
