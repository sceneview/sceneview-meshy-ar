# AR bench model

`model.glb` is the CC0 Sheen Chair (`khronos_sheen_chair.glb`), authored by Wayfair /
Eric Chadwick and distributed by Khronos glTF-Sample-Assets.

Source: https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/SheenChair
License: https://creativecommons.org/publicdomain/zero/1.0/

`model-centered.glb` is a recentered copy of the same CC0 source. Its pivot was
moved to the bounding-box center with glTF-Transform 4.5.1:

```sh
npx --yes @gltf-transform/cli@4.5.1 center --pivot center model.glb model-centered.glb
npx --yes @gltf-transform/cli@4.5.1 inspect model-centered.glb
```

`inspect` reports scene bounds `[-0.41328, -0.34312, -0.28513]` to
`[0.41328, 0.34312, 0.28513]`, centered on zero. Dimensions and materials are unchanged.
This variant exercises bottom alignment after a texture pass recenters a mesh.

These offline assets are used only in debug builds.

# Meshy bench model (`meshy-astronaut.glb`)

A stylized chibi astronaut generated with Meshy (Meshy 7.5, Image to 3D with PBR textures)
by Thomas Gorisse on December 7, 2026, then reduced with Meshy Remesh to 30,000 triangles
(9.1 MB). Meshy's web export has no real-world size (the raw file stands 1.90 m tall), so a root
node scales it to 25 cm, the height of a vinyl figure; Meshy's export dialog offers the same "Resize".
Generated on Meshy's free plan, so it is licensed [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/): credit "Thomas Gorisse, made with Meshy".
Run it with `--es model bench/meshy-astronaut.glb`, or dispatch the CI workflow with
`model: bench/meshy-astronaut.glb`.

# AR bench recording (`room.mp4`, not in git)

An 18-second ARCore session recording of a room, made on a Pixel 9 by the SceneView project
(Apache 2.0): `samples/android-demo/src/debug/assets/ar-recordings/bundled-pixel9-sample.mp4`
in https://github.com/sceneview/sceneview at tag v4.79.0. CI downloads it before the debug
build; copy it here by hand to replay it on a phone. Without it, the bench uses the live camera.

# Animated character (`character.glb`)

Khronos Fox, CC BY 4.0: PixelMannen (model), Tom Kranis (animation), Asobo Studio
and scurest (glTF adaptation). Converted from centimeters to meters and given
fixture clip aliases. Wave and Dance aliases replay Survey in this offline fixture.
Source: https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/Fox
License: https://creativecommons.org/licenses/by/4.0/
See `proxy/mock/CREDITS.md` for the same asset's changes and attribution.

# Meshy character (`astronaut-character.glb`, default for `--ez live_character true`)

The real output of the sample's character pipeline, run through the Meshy API (Pro plan) by
Thomas Gorisse on December 9, 2026: Text to 3D preview in A-pose (meshy-t2.5, 30,000 faces),
Retexture (meshy-7, PBR), Auto-Rigging at 0.35 m, Animation Library clips 0, 28, 591 and 326,
and one Text to Motion clip (swift, "celebrate like winning a race, jumping with both arms
raised") renamed `Victory`. 44 credits in all. Meshy returns one GLB per task; the clips were
merged onto the Y-up rigged mesh of the Walking task (same 28-joint skeleton) and pruned with
glTF-Transform 4.5.1. Meshy's Animation Library GLB comes with a Z-up `Armature` (rotated 90° about X),
while the rig's Walking/Running and Text to Motion GLBs are Y-up: the library clips' Hips tracks were
re-expressed in the Y-up armature before merging. In the app each task's GLB stays whole, so this only
matters when clips from different tasks share one file.
Every Meshy clip is in place, so `GlbGaits` measures speed from the planted feet.
Pass `--es character bench/character.glb` to replay the Fox fixture instead.
