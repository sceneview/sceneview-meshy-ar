package dev.sceneview.samples.meshy

/** Accept only GLB filenames directly under the debug bench assets, never URLs or traversal. */
internal fun benchModelPath(model: String?): String {
    val path = model ?: "bench/model.glb"
    require(Regex("bench/[A-Za-z0-9_-]+\\.glb").matches(path)) {
        "The model extra must name a GLB asset under bench/."
    }
    return path
}
