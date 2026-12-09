package dev.sceneview.samples.meshy.character

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.*
import kotlin.math.*

/** Offline GLB preparation, before Filament loads it. Removes horizontal root travel so the
 * anchor-local controller owns placement, then measures grounded foot velocity in meters.
 * Handles embedded float animation accessors, TRS/matrix parents and linear/step/cubic tracks.
 * Unsupported/compressed animation data fails explicitly instead of guessing a walking speed.
 */
object GlbGaits {
    data class Clip(val name: String, val seconds: Float, val gait: Gait?)
    data class Prepared(val file: File, val clips: List<Clip>)

    fun prepare(source: File, target: File): Prepared {
        val bytes = source.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(header.int == 0x46546c67 && header.int == 2) { "Expected a GLB 2.0 character." }
        val jsonLength = header.getInt(12)
        val doc = Json.parseToJsonElement(bytes.copyOfRange(20, 20 + jsonLength).decodeToString()).jsonObject
        val binStart = 20 + jsonLength + 8
        require(header.getInt(20 + jsonLength + 4) == 0x004e4942) { "Expected embedded animation data." }
        val bin = ByteBuffer.wrap(bytes.copyOfRange(binStart, bytes.size)).order(ByteOrder.LITTLE_ENDIAN)
        val nodes = doc["nodes"]!!.jsonArray.map { it.jsonObject }
        val parents = IntArray(nodes.size) { -1 }
        nodes.forEachIndexed { index, node -> node["children"]?.jsonArray?.forEach { parents[it.jsonPrimitive.int] = index } }
        fun restWorld(index: Int): FloatArray {
            if (index < 0) return floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
            val node = nodes[index]
            fun property(key: String, default: FloatArray) = node[key]?.jsonArray?.map { it.jsonPrimitive.float }?.toFloatArray() ?: default
            val local = property("matrix", trs(property("translation", floatArrayOf(0f,0f,0f)),
                property("rotation", floatArrayOf(0f,0f,0f,1f)), property("scale", floatArrayOf(1f,1f,1f))))
            return multiply(restWorld(parents[index]), local)
        }
        val accessors = doc["accessors"]!!.jsonArray
        val views = doc["bufferViews"]!!.jsonArray
        fun offset(accessor: Int, element: Int, component: Int): Int {
            val a = accessors[accessor].jsonObject
            require(a["componentType"]!!.jsonPrimitive.int == 5126 && a["sparse"] == null)
            val v = views[a["bufferView"]!!.jsonPrimitive.int].jsonObject
            val width = when (a["type"]!!.jsonPrimitive.content) { "SCALAR" -> 1; "VEC3" -> 3; "VEC4" -> 4; else -> error("Unsupported track") }
            return (v["byteOffset"]?.jsonPrimitive?.int ?: 0) + (a["byteOffset"]?.jsonPrimitive?.int ?: 0) +
                element * (v["byteStride"]?.jsonPrimitive?.int ?: width * 4) + component * 4
        }
        fun count(a: Int) = accessors[a].jsonObject["count"]!!.jsonPrimitive.int
        fun value(a: Int, i: Int, c: Int = 0) = bin.getFloat(offset(a, i, c))
        val clips = doc["animations"]?.jsonArray.orEmpty().mapIndexed { animationIndex, element ->
            val animation = element.jsonObject
            val samplers = animation["samplers"]!!.jsonArray
            data class Track(val node: Int, val path: String, val input: Int, val output: Int, val interpolation: String)
            val tracks = animation["channels"]!!.jsonArray.map { channel ->
                val c = channel.jsonObject; val t = c["target"]!!.jsonObject
                val sampler = samplers[c["sampler"]!!.jsonPrimitive.int].jsonObject
                Track(t["node"]!!.jsonPrimitive.int, t["path"]!!.jsonPrimitive.content,
                    sampler["input"]!!.jsonPrimitive.int, sampler["output"]!!.jsonPrimitive.int,
                    sampler["interpolation"]?.jsonPrimitive?.content ?: "LINEAR")
            }
            val duration = tracks.maxOf { value(it.input, count(it.input) - 1) }
            require(duration > 0 && duration.isFinite())
            // Topmost animated translation on each branch drives root motion (usually Hips).
            val translations = tracks.filter { it.path == "translation" }
            translations.filter { track ->
                var parent = parents[track.node]
                var ancestorAnimated = false
                while (parent >= 0) {
                    if (translations.any { it.node == parent }) ancestorAnimated = true
                    parent = parents[parent]
                }
                !ancestorAnimated
            }.forEach { track ->
                val cubic = track.interpolation == "CUBICSPLINE"
                val factor = if (cubic) 3 else 1
                val first = if (cubic) 1 else 0
                val last = (count(track.input) - 1) * factor + first
                val parent = restWorld(parents[track.node])
                val drift = FloatArray(3) { value(track.output, last, it) - value(track.output, first, it) }
                // Project the net drift onto the WORLD floor, then back into the parent basis.
                // Rigs may use Z-up bones under a rotated/scaled armature (including Fox).
                val world = floatArrayOf(parent[0]*drift[0]+parent[4]*drift[1]+parent[8]*drift[2], 0f,
                    parent[2]*drift[0]+parent[6]*drift[1]+parent[10]*drift[2])
                val horizontal = inverseVector(parent, world)
                for (axis in 0..2) {
                    for (i in 0 until count(track.input)) {
                        val fraction = value(track.input, i) / duration
                        val at = offset(track.output, i * factor + first, axis)
                        bin.putFloat(at, bin.getFloat(at) - horizontal[axis] * fraction)
                        if (cubic) for (tangent in listOf(0, 2)) {
                            val tangentAt = offset(track.output, i * 3 + tangent, axis)
                            bin.putFloat(tangentAt, bin.getFloat(tangentAt) - horizontal[axis] / duration)
                        }
                    }
                }
            }
            fun sample(track: Track, time: Float, width: Int): FloatArray {
                val n = count(track.input)
                var i = 0
                while (i + 1 < n && value(track.input, i + 1) <= time) i++
                val next = min(i + 1, n - 1)
                val dt = value(track.input, next) - value(track.input, i)
                val f = if (dt > 0) (time - value(track.input, i)) / dt else 0f
                val cubic = track.interpolation == "CUBICSPLINE"
                val a = FloatArray(width) { value(track.output, i * (if (cubic) 3 else 1) + (if (cubic) 1 else 0), it) }
                val b = FloatArray(width) { value(track.output, next * (if (cubic) 3 else 1) + (if (cubic) 1 else 0), it) }
                if (track.path == "rotation" && !cubic && a.indices.sumOf { (a[it] * b[it]).toDouble() } < 0) b.indices.forEach { b[it] = -b[it] }
                return FloatArray(width) { c -> when (track.interpolation) {
                    "STEP" -> a[c]
                    "LINEAR" -> a[c] + (b[c] - a[c]) * f
                    "CUBICSPLINE" -> (2*f*f*f-3*f*f+1)*a[c] + (f*f*f-2*f*f+f)*dt*value(track.output,i*3+2,c) +
                        (-2*f*f*f+3*f*f)*b[c] + (f*f*f-f*f)*dt*value(track.output,next*3,c)
                    else -> error("Unsupported animation interpolation")
                } }
            }
            val feet = nodes.indices.filter { Regex("foot|toe|paw", RegexOption.IGNORE_CASE).containsMatchIn(nodes[it]["name"]?.jsonPrimitive?.content.orEmpty()) }
            val samples = 120
            val paths = feet.associateWith { ArrayList<FloatArray>() }
            repeat(samples + 1) { frame ->
                val time = duration * frame / samples
                val worlds = arrayOfNulls<FloatArray>(nodes.size)
                fun world(index: Int): FloatArray {
                    worlds[index]?.let { return it }
                    val node = nodes[index]
                    fun property(path: String, default: FloatArray): FloatArray = tracks.firstOrNull { it.node == index && it.path == path }?.let {
                        sample(it, time, default.size)
                    } ?: node[path]?.jsonArray?.map { it.jsonPrimitive.float }?.toFloatArray() ?: default
                    val local = node["matrix"]?.jsonArray?.map { it.jsonPrimitive.float }?.toFloatArray() ?: trs(
                        property("translation", floatArrayOf(0f,0f,0f)), property("rotation", floatArrayOf(0f,0f,0f,1f)), property("scale", floatArrayOf(1f,1f,1f)))
                    val result = if (parents[index] >= 0) multiply(world(parents[index]), local) else local
                    worlds[index] = result
                    return result
                }
                feet.forEach { foot -> val m = world(foot); paths.getValue(foot).add(floatArrayOf(m[12],m[13],m[14])) }
            }
            val velocities = paths.values.flatMap { path ->
                val floor = path.minOf { it[1] }; val lift = path.maxOf { it[1] } - floor
                path.zipWithNext().filter { (a,b) -> a[1] <= floor + lift * 0.25f && b[1] <= floor + lift * 0.25f }
                    .map { (a,b) -> hypot(b[0]-a[0], b[2]-a[2]) * samples / duration }.filter { it > 0.01f }
            }.sorted()
            val speed = velocities.getOrNull(velocities.size / 2)
            Clip(animation["name"]?.jsonPrimitive?.content ?: "Animation_$animationIndex", duration,
                speed?.takeIf { it.isFinite() && it > 0.02f }?.let { Gait(it * duration, duration) })
        }
        // Rewrite JSON too: root accessors' old min/max are no longer correct.
        // POSITION accessors require min/max, so keep originals for non-animation accessors.
        val animatedOutputs = doc["animations"]?.jsonArray.orEmpty().flatMap { a -> a.jsonObject["samplers"]!!.jsonArray.map { it.jsonObject["output"]!!.jsonPrimitive.int } }.toSet()
        val finalDoc = JsonObject(doc + ("accessors" to JsonArray(accessors.mapIndexed { i,a ->
            if (i in animatedOutputs) JsonObject(a.jsonObject.filterKeys { it != "min" && it != "max" }) else a
        })))
        val json = finalDoc.toString().encodeToByteArray()
        val padded = (json.size + 3) / 4 * 4
        val out = ByteBuffer.allocate(12 + 8 + padded + 8 + bin.capacity()).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546c67).putInt(2).putInt(out.capacity()).putInt(padded).putInt(0x4e4f534a).put(json)
        repeat(padded-json.size) { out.put(0x20.toByte()) }
        out.putInt(bin.capacity()).putInt(0x004e4942).put(bin.array())
        target.parentFile?.mkdirs(); target.writeBytes(out.array())
        return Prepared(target, clips)
    }

    private fun inverseVector(m: FloatArray, v: FloatArray): FloatArray {
        fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0])
        fun dot(a: FloatArray, b: FloatArray) = a.indices.sumOf { (a[it]*b[it]).toDouble() }.toFloat()
        val a=floatArrayOf(m[0],m[1],m[2]); val b=floatArrayOf(m[4],m[5],m[6]); val c=floatArrayOf(m[8],m[9],m[10])
        val det=dot(a,cross(b,c)); require(abs(det)>1e-12f) { "Singular rig transform" }
        return floatArrayOf(dot(v,cross(b,c))/det,dot(v,cross(c,a))/det,dot(v,cross(a,b))/det)
    }
    private fun multiply(a: FloatArray, b: FloatArray) = FloatArray(16) { i ->
        val row = i % 4; val col = i / 4
        (0..3).sumOf { (a[it*4+row]*b[col*4+it]).toDouble() }.toFloat()
    }
    private fun trs(t: FloatArray, q: FloatArray, s: FloatArray): FloatArray {
        val norm = sqrt(q.sumOf { (it*it).toDouble() }).toFloat().coerceAtLeast(0.00001f)
        val x=q[0]/norm; val y=q[1]/norm; val z=q[2]/norm; val w=q[3]/norm
        return floatArrayOf((1-2*y*y-2*z*z)*s[0],(2*x*y+2*z*w)*s[0],(2*x*z-2*y*w)*s[0],0f,
            (2*x*y-2*z*w)*s[1],(1-2*x*x-2*z*z)*s[1],(2*y*z+2*x*w)*s[1],0f,
            (2*x*z+2*y*w)*s[2],(2*y*z-2*x*w)*s[2],(1-2*x*x-2*y*y)*s[2],0f,t[0],t[1],t[2],1f)
    }
}
