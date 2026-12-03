# AR bench model

`model.glb` is the CC0 Sheen Chair (`khronos_sheen_chair.glb`), authored by Wayfair /
Eric Chadwick and distributed by Khronos glTF-Sample-Assets.

Source: https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/SheenChair
License: https://creativecommons.org/publicdomain/zero/1.0/

This offline asset is used only in debug builds. Its generic path allows replacing
it with a Meshy-generated GLB once credits are available; update this credit then.

# AR bench recording (`room.mp4`, not in git)

An 18-second ARCore session recording of a room, made on a Pixel 9 by the SceneView project
(Apache 2.0): `samples/android-demo/src/debug/assets/ar-recordings/bundled-pixel9-sample.mp4`
in https://github.com/sceneview/sceneview at tag v4.79.0. CI downloads it before the debug
build; copy it here by hand to replay it on a phone. Without it, the bench uses the live camera.
