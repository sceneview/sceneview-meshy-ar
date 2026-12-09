package dev.sceneview.meshy

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CharacterClientTest {
    @Test fun `character creates use documented routes and omit exclusive null fields`() = runBlocking {
        ClientHarness().use { h ->
            val client = h.client()
            val calls: List<Triple<String, String, suspend () -> MeshyTask>> = listOf(
                Triple("rigging", """{"input_task_id":"model-123","animation_type":"biped","height_meters":1.7}""") {
                    client.createRigging(RiggingRequest(inputTaskId = "model-123"))
                },
                Triple("rigging/check", """{"input_task_id":"model-123"}""") {
                    client.createRiggingCheck(RiggingCheckRequest("model-123"))
                },
                Triple("animations", """{"rig_task_id":"rig-123","action_ids":[0,28,63]}""") {
                    client.createAnimation(AnimationRequest("rig-123", actionIds = listOf(0,28,63)))
                },
                Triple("animations", """{"rig_task_id":"rig-123","motion_task_id":"motion-123"}""") {
                    client.createAnimation(AnimationRequest("rig-123", motionTaskId = "motion-123"))
                },
                Triple("text-to-motion", """{"prompt":"Wave and bow","duration":4.5,"mode":"swift"}""") {
                    client.createTextToMotion(TextToMotionRequest("Wave and bow", duration = 4.5f))
                },
            )
            for ((route, expected, call) in calls) {
                h.server.enqueue(response(fixture("pending"), code = 202))
                call()
                val request = h.server.takeRequest()
                assertEquals("/openapi/v2/$route", request.target)
                assertEquals(meshyJson.parseToJsonElement(expected), meshyJson.parseToJsonElement(request.body!!.utf8()))
                assertNull(request.headers["Authorization"])
            }
        }
    }
    @Test fun `free library response is a bare array with clip keys`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response("""[{"action_id":28,"name":"Big Wave Hello","key":"Big_Wave_Hello","category":"DailyActions","sub_category":"Interacting","preview_url":"https://cdn.meshy.ai/wave.gif","rig_type":"biped"}]"""))
            val action = h.client().listAnimations().single()
            assertEquals(28, action.actionId)
            assertEquals("Big_Wave_Hello", action.key)
            assertEquals("/openapi/v2/animations/library", h.server.takeRequest().target)
        }
    }
    @Test fun `decodes documented successful character outputs and non-riggable reasons`() {
        val rig = meshyJson.decodeFromString<MeshyTask>(fixture("rig_succeeded"))
        assertNotNull(rig.output?.basicAnimations?.walkingGlbUrl)
        assertNotNull(rig.output?.riggedCharacterGlbUrl)
        val check = meshyJson.decodeFromString<MeshyTask>(fixture("rig_check_succeeded"))
        assertEquals(false, check.output?.riggable)
        assertEquals("limbs_not_separated", check.output?.reasons?.single()?.code)
        assertNotNull(meshyJson.decodeFromString<MeshyTask>(fixture("animation_succeeded")).output?.animationGlbUrl)
        assertNotNull(meshyJson.decodeFromString<MeshyTask>(fixture("motion_succeeded")).output?.motionUrl)
    }
    @Test fun `rejects invalid selectors before transport`() = runBlocking {
        ClientHarness().use { h ->
            val client = h.client()
            for (request in listOf(AnimationRequest("rig"), AnimationRequest("rig", actionId = 28, motionTaskId = "motion"),
                AnimationRequest("rig", actionIds = emptyList()), AnimationRequest("rig", actionIds = listOf(28,28)))) {
                try { client.createAnimation(request); fail("Expected selector validation") } catch (_: IllegalArgumentException) { }
            }
            for (duration in listOf(1.5f, 10.5f, 2.25f, Float.NaN)) {
                try { client.createTextToMotion(TextToMotionRequest("jump", duration)); fail("Expected duration validation") } catch (_: IllegalArgumentException) { }
            }
            assertEquals(0, h.server.requestCount)
        }
    }
}
