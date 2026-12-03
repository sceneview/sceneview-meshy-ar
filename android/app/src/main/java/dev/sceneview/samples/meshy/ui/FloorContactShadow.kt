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
import io.github.sceneview.node.ContactShadowFootprint

/** Width of the soft band around the footprint, in meters at scale 1. */
private const val SHADOW_FADE_METERS = 0.12f

/** Darkness at the model's outline: strong enough to read on a light floor in a camera feed. */
private const val SHADOW_INTENSITY = 0.6f

/**
 * A soft dark pool on the floor around the model's footprint, so the model reads as standing on
 * the surface instead of floating. The shader draws it: it needs no light and no shadow map.
 *
 * Declare it next to a `ModelNode` whose `centerOrigin` is `Position(0, -1, 0)`, under the same
 * parent: the footprint is then centered on the parent's origin. Pass the model node's scale
 * and yaw so the pool follows a pinch or a twist.
 */
@Composable
fun SceneScope.FloorContactShadow(model: ModelInstance, scale: Float = 1f, yawDegrees: Float = 0f) {
    val halfExtent = model.model.restPoseBoundingBox.halfExtent
    ContactShadow(
        // The quad must cover the footprint plus the fade on every side.
        size =
            Size(
                x = 2f * (halfExtent[0] + SHADOW_FADE_METERS),
                y = 0f,
                z = 2f * (halfExtent[2] + SHADOW_FADE_METERS),
            ),
        intensity = SHADOW_INTENSITY,
        footprint =
            ContactShadowFootprint(
                halfU = halfExtent[0],
                halfV = halfExtent[2],
                fade = SHADOW_FADE_METERS,
            ),
        position = Position(x = 0f),
        rotation = Rotation(y = yawDegrees),
        scale = Scale(scale),
    )
}
