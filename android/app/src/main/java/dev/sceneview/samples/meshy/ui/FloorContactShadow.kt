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
 * Full strength over a camera feed. SceneView stores the AR camera image in a tone-mapped HDR
 * space, where a partly transparent pool barely darkens a light floor; the fade keeps the edge soft.
 */
const val AR_SHADOW_INTENSITY = 1f

/**
 * A soft dark pool on the floor under the model, so the model reads as standing on the surface
 * instead of floating. The shader draws it: it needs no light and no shadow map.
 *
 * Declare it next to a `ModelNode` whose `centerOrigin` is `Position(0, -1, 0)`, under the same
 * parent: the pool is then centered on the parent's origin. Pass the model node's scale and yaw
 * so the pool follows a pinch or a twist. In AR, pass [AR_SHADOW_INTENSITY].
 */
@Composable
fun SceneScope.FloorContactShadow(
    model: ModelInstance,
    scale: Float = 1f,
    yawDegrees: Float = 0f,
    intensity: Float = ContactShadowContext.Floor.intensity,
) {
    val halfExtent = model.model.restPoseBoundingBox.halfExtent
    ContactShadow(
        // Size the quad so the dark ellipse covers the footprint; the fade spreads beyond it.
        size =
            Size(
                x = halfExtent[0] / FLOOR_DARK_RADIUS,
                y = 0f,
                z = halfExtent[2] / FLOOR_DARK_RADIUS,
            ),
        context = ContactShadowContext.Floor,
        intensity = intensity,
        position = Position(x = 0f),
        rotation = Rotation(y = yawDegrees),
        scale = Scale(scale),
    )
}
