package dev.sceneview.meshy

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Forward-compatible v2 JSON, including explicit request defaults. */
val meshyJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Meshy model docs: fixed Smart Topology geometry for a mobile face-count budget. */
const val MOBILE_GEOMETRY_MODEL = "meshy-t2.5"

/** Mobile defaults shared by all request classes; the face count is a target, not a guarantee. */
const val MOBILE_POLYCOUNT = 30_000
/** Keep texture memory modest on phones. */
const val MOBILE_TEXTURE_RESOLUTION = "2k"
/** Meshy model docs: Meshy 7 supports a text prompt and PBR with every geometry model. */
const val MOBILE_TEXTURE_MODEL = "meshy-7"
/** Estimate dimensions in meters. */
const val MOBILE_AUTO_SIZE = true
/** Place the pivot on the support surface. */
const val MOBILE_ORIGIN_AT = "bottom"
/** Include normal, roughness and metallic maps. */
const val MOBILE_ENABLE_PBR = true

/**
 * Untextured mesh request. Meshy model docs: Smart Topology targets up to 30,000 triangles
 * directly and ignores should_remesh. Override mobile defaults for your use case.
 * Through this sample's proxy, Meshy receives the TypeScript defaults from meshy-client-ts:
 * the proxy keeps only the prompt. Kotlin defaults apply when a server calls Meshy directly
 * with this client.
 */
@Serializable
data class TextPreviewRequest(
    val prompt: String,
    @SerialName("should_texture") val shouldTexture: Boolean = false,
    @SerialName("ai_model") val aiModel: String = MOBILE_GEOMETRY_MODEL,
    @SerialName("auto_size") val autoSize: Boolean = MOBILE_AUTO_SIZE,
    @SerialName("origin_at") val originAt: String = MOBILE_ORIGIN_AT,
    @SerialName("target_formats") val targetFormats: List<String> = listOf("glb"),
    @SerialName("target_polycount") val targetPolycount: Int = MOBILE_POLYCOUNT,
)

/**
 * PBR texture request for a successful preview. Meshy Retexture docs: with input_task_id and
 * kept UVs, the mesh keeps its size and position. Otherwise it keeps its size and Meshy centers it.
 * A preview older than three days fails Retexture with input_task_expired (except Enterprise).
 */
@Serializable
data class RefineRequest(
    @SerialName("input_task_id") val inputTaskId: String,
    @SerialName("texture_prompt") val texturePrompt: String,
    @SerialName("texture_model") val textureModel: String = MOBILE_TEXTURE_MODEL,
    // Meshy Retexture docs: "auto" keeps usable UVs and generates new ones otherwise.
    // "preserve" fails with model_insufficient_uv when all UVs fit in a box smaller than
    // 5% of the UV square. A model without UVs gets new ones in every mode.
    @SerialName("uv_mode") val uvMode: String = "auto",
    @SerialName("enable_pbr") val enablePbr: Boolean = MOBILE_ENABLE_PBR,
    @SerialName("texture_resolution") val textureResolution: String = MOBILE_TEXTURE_RESOLUTION,
    @SerialName("target_formats") val targetFormats: List<String> = listOf("glb"),
)

/** Known v2 states; future states remain pollable as UNKNOWN. */
@Serializable(with = TaskStatusSerializer::class)
enum class TaskStatus {
    PENDING,
    IN_PROGRESS,
    SUCCEEDED,
    FAILED,
    CANCELED,
    UNKNOWN;

    /** Whether polling must stop at this status. */
    val isFinal: Boolean
        get() = this == SUCCEEDED || this == FAILED || this == CANCELED
}

/** Decodes future server states without breaking existing clients. */
object TaskStatusSerializer : KSerializer<TaskStatus> {
    override val descriptor = PrimitiveSerialDescriptor("TaskStatus", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder) =
        runCatching { TaskStatus.valueOf(decoder.decodeString()) }.getOrDefault(TaskStatus.UNKNOWN)

    override fun serialize(encoder: Encoder, value: TaskStatus) = encoder.encodeString(value.name)
}

/** Unified v2 task returned by both creation and reads. */
@Serializable
data class MeshyTask(
    val id: String,
    val type: String = "",
    val status: TaskStatus,
    val progress: Int = 0,
    val input: JsonObject? = null,
    val output: TaskOutput? = null,
    @SerialName("task_error") val taskError: TaskError? = null,
)

/** Generated signed asset locations, available after success. */
@Serializable
data class TaskOutput(
    @SerialName("model_urls") val modelUrls: ModelUrls? = null,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    @SerialName("rigged_character_glb_url") val riggedCharacterGlbUrl: String? = null,
    @SerialName("basic_animations") val basicAnimations: BasicAnimations? = null,
    @SerialName("animation_glb_url") val animationGlbUrl: String? = null,
    @SerialName("motion_url") val motionUrl: String? = null,
    val riggable: Boolean? = null,
    val animatable: Boolean? = null,
    @SerialName("animation_type") val animationType: String? = null,
    val reasons: List<RiggingReason> = emptyList(),
)

/** GLB location from a successful generation. */
@Serializable data class ModelUrls(val glb: String? = null)

/** Failure reported by a task after it was accepted. */
@Serializable
data class TaskError(
    val type: String,
    val code: String? = null,
    val message: String,
    @SerialName("doc_url") val docUrl: String? = null,
)

/** HTTP error body; some text requests return only a message. */
@Serializable
data class ApiError(
    val type: String? = null,
    val code: String? = null,
    val message: String = "Request failed.",
    @SerialName("doc_url") val docUrl: String? = null,
)

/** Typed failures for transport, HTTP, task and polling errors. */
sealed class MeshyException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** HTTP 401: fix authentication before trying again. */
    class Unauthorized :
        MeshyException("Authentication failed. Check the proxy's key and app token.")

    /** HTTP 402: inspect the account plan, balance or monthly limit. */
    class InsufficientCredits :
        MeshyException("Check your Meshy credits, monthly limit and paid plan.")

    /** HTTP 429; [code] selects the guidance and [retryAfter] is seconds when present. */
    class RateLimited(val retryAfter: Long?, val code: String?, message: String) :
        MeshyException(
            when (code) {
                "rate_limit_exceeded" ->
                    if (retryAfter != null) "Too many requests. Wait $retryAfter seconds."
                    else "Too many requests."
                "pending_task_limit_reached" ->
                    "Too many tasks are queued. Wait for one to finish."
                else -> message
            }
        )

    /** Non-retryable HTTP/input/output error with an actionable message. */
    class BadRequest(message: String) : MeshyException(message)

    /** Final FAILED or CANCELED task; inspect [taskError] for the upstream reason. */
    class TaskFailed(val taskError: TaskError) : MeshyException(taskError.message)

    /** The polling deadline elapsed; the remote task may still finish. */
    class Timeout : MeshyException("Stopped waiting. The task may still finish on Meshy.")

    /** Transport, response decoding or transient server failure. */
    class Network(
        message: String = "Connection failed. Check your network and proxy.",
        cause: Throwable? = null,
    ) : MeshyException(message, cause)
}

/** Rigging docs: "The character must face the +Z axis"; at most 380,000 triangles.
 * https://docs.meshy.ai/api/v2/rigging.md
 * Exactly one source is required. height_meters sets the rig's real height; files use meters.
 */
@Serializable
data class RiggingRequest(
    @SerialName("input_task_id") val inputTaskId: String? = null,
    @SerialName("model_url") val modelUrl: String? = null,
    @SerialName("animation_type") val animationType: String = "biped",
    @SerialName("height_meters") val heightMeters: Float = 1.7f,
)

/** Rigging Check docs: "output has no file URLs". Costs one credit.
 * https://docs.meshy.ai/api/v2/rigging-check.md
 */
@Serializable
data class RiggingCheckRequest(@SerialName("input_task_id") val inputTaskId: String)
@Serializable data class RiggingReason(val code: String, val message: String)
@Serializable
data class BasicAnimations(
    @SerialName("walking_glb_url") val walkingGlbUrl: String? = null,
    @SerialName("running_glb_url") val runningGlbUrl: String? = null,
)

/** Animation docs: "Send exactly one of action_id, action_ids, and motion_task_id".
 * Up to ten distinct actions become one GLB, one clip per action. Motion expires in three days.
 * https://docs.meshy.ai/api/v2/animation.md
 */
@Serializable
data class AnimationRequest(
    @SerialName("rig_task_id") val rigTaskId: String,
    @SerialName("action_id") val actionId: Int? = null,
    @SerialName("action_ids") val actionIds: List<Int>? = null,
    @SerialName("motion_task_id") val motionTaskId: String? = null,
)

/** Text to Motion docs: "from 2 to 10 in steps of 0.5" seconds, prompt at most 400 characters.
 * Swift is this client's cheaper default; apply output through Animation.motion_task_id.
 * https://docs.meshy.ai/api/v2/text-to-motion.md
 */
@Serializable
data class TextToMotionRequest(val prompt: String, val duration: Float = 4f, val mode: String = "swift")

/** Free library response is an array, ordered by action_id. Clip names use the key.
 * https://docs.meshy.ai/api/v2/animation.md#list-animations
 */
@Serializable
data class LibraryAnimation(
    @SerialName("action_id") val actionId: Int,
    val name: String,
    val key: String,
    val category: String = "",
    @SerialName("sub_category") val subCategory: String = "",
    @SerialName("preview_url") val previewUrl: String = "",
    @SerialName("rig_type") val rigType: String = "biped",
)
