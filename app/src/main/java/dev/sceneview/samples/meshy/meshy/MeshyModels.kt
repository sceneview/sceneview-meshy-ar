package dev.sceneview.samples.meshy.meshy

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

val meshyJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

// A modest remesh budget for a single mobile AR object, not a guaranteed triangle count.
const val MOBILE_POLYCOUNT = 30_000

@Serializable
data class TextPreviewRequest(
    val prompt: String,
    @SerialName("should_texture") val shouldTexture: Boolean = false,
    @SerialName("ai_model") val aiModel: String = "latest",
    @SerialName("auto_size") val autoSize: Boolean = true,
    @SerialName("origin_at") val originAt: String = "bottom",
    @SerialName("target_formats") val targetFormats: List<String> = listOf("glb"),
    @SerialName("should_remesh") val shouldRemesh: Boolean = true,
    @SerialName("target_polycount") val targetPolycount: Int = MOBILE_POLYCOUNT,
)

@Serializable
data class RefineRequest(
    @SerialName("input_task_id") val inputTaskId: String,
    @SerialName("texture_prompt") val texturePrompt: String,
    @SerialName("texture_model") val textureModel: String = "meshy-7",
    // Keep the preview's UVs, dimensions and bottom origin through retexturing.
    @SerialName("uv_mode") val uvMode: String = "preserve",
    @SerialName("enable_pbr") val enablePbr: Boolean = true,
    @SerialName("texture_resolution") val textureResolution: String = "2k",
    @SerialName("target_formats") val targetFormats: List<String> = listOf("glb"),
)

@Serializable
data class ImageRequest(
    @SerialName("image_url") val imageUrl: String,
    @SerialName("should_texture") val shouldTexture: Boolean = true,
    @SerialName("texture_model") val textureModel: String = "meshy-7",
    @SerialName("enable_pbr") val enablePbr: Boolean = true,
    @SerialName("auto_size") val autoSize: Boolean = true,
    @SerialName("origin_at") val originAt: String = "bottom",
    @SerialName("should_remesh") val shouldRemesh: Boolean = true,
    @SerialName("target_polycount") val targetPolycount: Int = MOBILE_POLYCOUNT,
    @SerialName("target_formats") val targetFormats: List<String> = listOf("glb"),
)

@Serializable(with = TaskStatusSerializer::class)
enum class TaskStatus {
    PENDING, IN_PROGRESS, SUCCEEDED, FAILED, CANCELED, UNKNOWN;
    val isFinal: Boolean get() = this == SUCCEEDED || this == FAILED || this == CANCELED
}

object TaskStatusSerializer : KSerializer<TaskStatus> {
    override val descriptor = PrimitiveSerialDescriptor("TaskStatus", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder) =
        runCatching { TaskStatus.valueOf(decoder.decodeString()) }.getOrDefault(TaskStatus.UNKNOWN)
    override fun serialize(encoder: Encoder, value: TaskStatus) = encoder.encodeString(value.name)
}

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

@Serializable
data class TaskOutput(
    @SerialName("model_urls") val modelUrls: ModelUrls? = null,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
)

@Serializable
data class ModelUrls(val glb: String? = null)

@Serializable
data class TaskError(
    val type: String,
    val code: String? = null,
    val message: String,
    @SerialName("doc_url") val docUrl: String? = null,
)

@Serializable
data class ApiError(
    val type: String? = null,
    val code: String? = null,
    val message: String = "Request failed.",
    @SerialName("doc_url") val docUrl: String? = null,
)

sealed class MeshyException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized : MeshyException("Authentication failed. Check the proxy's key and app token.")
    class InsufficientCredits : MeshyException("Check your Meshy credits, monthly limit and paid plan.")
    class RateLimited(val retryAfter: Long?, val code: String?) : MeshyException(
        if (retryAfter != null) "Rate limited. Wait $retryAfter seconds."
        else "The task queue is full. Wait for a running task to finish.",
    )
    class BadRequest(message: String) : MeshyException(message)
    class TaskFailed(val taskError: TaskError) : MeshyException(taskError.message)
    class Timeout : MeshyException("Stopped waiting after 10 minutes. The task may still finish on Meshy.")
    class Network(message: String = "Connection failed. Check your network and proxy.", cause: Throwable? = null) : MeshyException(message, cause)
}
