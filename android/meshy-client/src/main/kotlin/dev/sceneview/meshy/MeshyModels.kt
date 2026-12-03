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

/** Mobile defaults shared by all request classes; the face count is a target, not a guarantee. */
const val MOBILE_POLYCOUNT = 30_000
/** Keep texture memory modest on phones. */
const val MOBILE_TEXTURE_RESOLUTION = "2k"
/** Generate PBR maps with Meshy 7. */
const val MOBILE_TEXTURE_MODEL = "meshy-7"
/** Estimate dimensions in meters. */
const val MOBILE_AUTO_SIZE = true
/** Place the pivot on the support surface. */
const val MOBILE_ORIGIN_AT = "bottom"
/** Include normal, roughness and metallic maps. */
const val MOBILE_ENABLE_PBR = true

/** Untextured mesh request; override any mobile default for your use case. */
@Serializable
data class TextPreviewRequest(
    val prompt: String,
    @SerialName("should_texture") val shouldTexture: Boolean = false,
    @SerialName("ai_model") val aiModel: String = "latest",
    @SerialName("auto_size") val autoSize: Boolean = MOBILE_AUTO_SIZE,
    @SerialName("origin_at") val originAt: String = MOBILE_ORIGIN_AT,
    @SerialName("target_formats") val targetFormats: List<String> = listOf("glb"),
    @SerialName("should_remesh") val shouldRemesh: Boolean = true,
    @SerialName("target_polycount") val targetPolycount: Int = MOBILE_POLYCOUNT,
)

/**
 * PBR texture request for a successful preview. Meshy Retexture docs: with input_task_id and
 * kept UVs, the mesh keeps its size and position. Otherwise it keeps its size and Meshy centers it.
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
