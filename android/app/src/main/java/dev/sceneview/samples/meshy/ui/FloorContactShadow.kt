package dev.sceneview.samples.meshy.ui

import androidx.compose.runtime.Composable
import io.github.sceneview.SceneScope
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Scale
import io.github.sceneview.math.Size
import io.github.sceneview.model.ModelInstance
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.node.ContactShadowContext

/**
 * The floor context's fully dark ellipse reaches 0.30 of the quad from its center (SceneView's
 * `ContactShadowContext.Floor`), then fades out.
 */
private const val FLOOR_DARK_RADIUS = 0.30f

/**
 * Strength over a camera feed. SceneView stores the AR camera image in a tone-mapped HDR space,
 * where a lighter pool barely darkens a light floor: on a Pixel 4a, 0.55 does not show, 1.0 turns
 * opaque black, and 0.9 leaves the floor visible under a soft dark pool.
 */
const val AR_SHADOW_INTENSITY = 0.9f

/**
 * A soft dark pool on the floor under the model, so the model reads as standing on the surface
 * instead of floating. The shader draws it: it needs no light and no shadow map.
 *
 * Declare it next to a `ModelNode` whose `centerOrigin` is `Position(0, -1, 0)`, under the same
 * parent: the pool is then centered on the parent's origin. Pass the model node's scale and yaw
 * so the pool follows a pinch or a twist. In AR, pass [AR_SHADOW_INTENSITY].
 * [footprintScale] narrows a character's rest-pose bounds (which may include outstretched arms).
 */
@Composable
fun SceneScope.FloorContactShadow(
    model: ModelInstance,
    scale: Float = 1f,
    yawDegrees: Float = 0f,
    intensity: Float = ContactShadowContext.Floor.intensity,
    footprintScale: Float = 1f,
) {
    val halfExtent = model.model.restPoseBoundingBox.halfExtent
    ContactShadow(
        // Size the quad so the dark ellipse covers the footprint; the fade spreads beyond it.
        size =
            Size(
                x = halfExtent[0] * footprintScale / FLOOR_DARK_RADIUS,
                y = 0f,
                z = halfExtent[2] * footprintScale / FLOOR_DARK_RADIUS,
            ),
        context = ContactShadowContext.Floor,
        intensity = intensity,
        position = Position(x = 0f),
        rotation = Rotation(y = yawDegrees),
        scale = Scale(scale),
    )
}
