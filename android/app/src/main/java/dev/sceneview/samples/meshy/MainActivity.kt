package dev.sceneview.samples.meshy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.sceneview.meshy.MeshyClient
import dev.sceneview.samples.meshy.ui.ArPlacementScreen
import dev.sceneview.samples.meshy.ui.GenerateScreen
import dev.sceneview.samples.meshy.ui.LiveCharacterScreen
import dev.sceneview.samples.meshy.ui.StudioColorScheme
import dev.sceneview.samples.meshy.character.CharacterViewModel
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Debug captures (guide clips): `--ez capture true` hides the system bars, and
        // `--ez replay_room true` places models in a recorded room instead of the live camera,
        // for a phone on a stand that sees no floor.
        if (BuildConfig.DEBUG && intent.getBooleanExtra("capture", false)) hideSystemBarsForCapture()
        val replayRoom = BuildConfig.DEBUG && intent.getBooleanExtra("replay_room", false)
        // `--ez guide1 true` keeps a guide-1 capture on its own flow (no living-character entry).
        val guide1 = BuildConfig.DEBUG && intent.getBooleanExtra("guide1", false)
        // `--ef fill_lux 30000` tunes the AR fill light on the bench without a rebuild.
        val fillLux =
            if (BuildConfig.DEBUG) intent.getFloatExtra("fill_lux", DEFAULT_FILL_LUX) else DEFAULT_FILL_LUX
        // `--es cached_glb <path> --ez cached_textured true --es cached_prompt "…"` reopens a model
        // generated earlier, for captures that must not pay for a second generation.
        val cached =
            if (BuildConfig.DEBUG) intent.getStringExtra("cached_glb")?.let { path ->
                CachedModel(
                    file = File(path),
                    textured = intent.getBooleanExtra("cached_textured", true),
                    prompt = intent.getStringExtra("cached_prompt").orEmpty(),
                )
            } else null
        setContent {
            // One dark studio look in both system themes: the guide's screens are its stage.
            MaterialTheme(colorScheme = StudioColorScheme) {
                val generation: GenerationViewModel =
                    viewModel(factory = GenerationFactory(cacheDir))
                val character: CharacterViewModel = viewModel(factory = GenerationFactory(cacheDir))
                SampleContent(generation, character, replayRoom, guide1, fillLux, cached)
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
        return (if (modelClass == CharacterViewModel::class.java) CharacterViewModel(client, cacheDir)
            else GenerationViewModel(client = client, cacheDir = cacheDir)) as T
    }
}

@Composable
private fun SampleContent(
    generation: GenerationViewModel,
    character: CharacterViewModel,
    replayRoom: Boolean,
    guide1: Boolean,
    fillLux: Float,
    cached: CachedModel?,
) {
    val state by generation.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var replay by remember { mutableStateOf<File?>(null) }
    LaunchedEffect(replayRoom) { if (replayRoom) replay = extractReplayRoom(context) }
    var arFile by rememberSaveable { mutableStateOf<String?>(null) }
    // Held here, above the screens, so the prompt is still there after a trip to AR.
    var prompt by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(cached) {
        cached?.let {
            prompt = it.prompt
            generation.showCached(file = it.file, textured = it.textured, prompt = it.prompt)
        }
    }
    var live by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = arFile != null || live) { arFile = null; live = false }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            val path = arFile
            if (live) {
                LiveCharacterScreen(character, onBack = { live = false })
            } else if (path == null) {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    GenerateScreen(
                        state = state,
                        viewModel = generation,
                        prompt = prompt,
                        onPromptChange = { prompt = it },
                        showCharacterEntry = !guide1,
                        onPlace = { arFile = it.absolutePath },
                        onBringToLife = { character.begin(it); live = true },
                    )
                }
            } else {
                // The camera fills the screen; only the HUD inside keeps clear of the system bars.
                ArPlacementScreen(
                    file = File(path),
                    onBack = { arFile = null },
                    playback = replay,
                    fillLightLux = fillLux,
                )
            }
        }
    }
}

/** A soft key light on the model in AR, so a dim room doesn't turn glossy paint black. */
private const val DEFAULT_FILL_LUX = 30_000f

private data class CachedModel(val file: File, val textured: Boolean, val prompt: String)
