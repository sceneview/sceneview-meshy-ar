package dev.sceneview.samples.meshy.ui

import androidx.compose.runtime.Composable
import io.github.sceneview.NodeScope
import io.github.sceneview.math.Position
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
 * Declare it inside the model's own `ModelNode { }` content. It sits at the model's bottom
 * center in model space, so it follows the model when the user twists or pinches it.
 */
@Composable
fun NodeScope.FloorContactShadow(model: ModelInstance) {
    val bounds = model.model.restPoseBoundingBox
    val center = bounds.center
    val halfExtent = bounds.halfExtent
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
        position = Position(x = center[0], y = center[1] - halfExtent[1], z = center[2]),
    )
}
