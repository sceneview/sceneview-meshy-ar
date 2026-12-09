# Mock model

`model.glb` is `khronos_sheen_chair.glb` from SceneView's demo assets,
originally Sheen Chair by Wayfair / Eric Chadwick, distributed under CC0.

Source: https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/SheenChair
License: https://creativecommons.org/publicdomain/zero/1.0/

The mock serves the original chair for every prompt, including preview tasks.
It simulates the API lifecycle, not geometry generation. No thumbnail is supplied.

## Animated character (`character.glb`)

Khronos **Fox**, CC BY 4.0: model by PixelMannen (fox and shiba), animation by
Tom Kranis, adapted for glTF by Asobo Studio and scurest.
Source: https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/Fox
License: https://creativecommons.org/licenses/by/4.0/
Copied from SceneView's `khronos_fox.glb`. Changes: a 0.01 scene parent converts
centimeters to meters; Survey/Walk/Run are aliased as Idle/Walking/Running;
two copies of Survey stand in for the mock action clips. These are offline
fixture motions, not generated Meshy animations. The original copyright is retained.
