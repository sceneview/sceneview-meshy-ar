package dev.sceneview.samples.meshy.ui

import androidx.compose.runtime.Composable
import com.google.android.filament.LightManager
import io.github.sceneview.SceneScope
import io.github.sceneview.math.Direction
import kotlin.math.sqrt

/**
 * A soft key light over the camera's shoulder, on top of ARCore's light estimate. In a dim room
 * the estimate alone leaves glossy paint nearly black; this keeps its highlights. It casts no
 * shadow: the contact shadow under the model stays the only one, as in the room.
 *
 * The direction is in session space, where ARCore starts the camera looking down -z: the light
 * comes from above and behind the first camera pose, a little to its left.
 */
@Composable
fun SceneScope.ArFillLight(lux: Float) {
    if (lux <= 0f) return
    LightNode(
        type = LightManager.Type.DIRECTIONAL,
        intensity = lux,
        direction = FILL_DIRECTION,
        apply = { castShadows(false) },
    )
}

private val FILL_DIRECTION: Direction =
    Direction(x = .35f, y = -.6f, z = -.72f).let { d ->
        val length = sqrt(d.x * d.x + d.y * d.y + d.z * d.z)
        Direction(x = d.x / length, y = d.y / length, z = d.z / length)
    }
