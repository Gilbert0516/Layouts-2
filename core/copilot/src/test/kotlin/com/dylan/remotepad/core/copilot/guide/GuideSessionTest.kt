package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotFrame
import com.dylan.remotepad.core.copilot.client.CopilotProvider
import com.dylan.remotepad.core.copilot.client.CopilotTurn
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuideSessionTest {

    private val session = GuideSession(object : GuideClient {
        override fun research(request: GuideRequest): Flow<GuideEvent> = emptyFlow()
    })
    private val config = ProviderConfig(CopilotProvider.ANTHROPIC, "k", "claude-x", "https://api.anthropic.com/v1/")
    private val sections = GuideSections("Summary", "Prep", "Steps", "Pitfalls")

    private fun request(followUp: String? = null, frame: CopilotFrame? = null) = GuideRequest(
        config = config, topic = "Malenia", gameName = "Elden Ring", isPs5 = true, languageName = "English",
        sections = sections, depth = GuideDepth.MEDIUM, searchInEnglishToo = true, followUp = followUp, frame = frame,
    )

    private fun result(md: String) = GuideResult(md, listOf(GuideSource("https://w.example", "W")), 2, null, null, true)

    @Test
    fun firstResearchCreatesGuide() {
        val guide = session.merge(null, request(), result("# Guide v1"), now = 100)
        assertEquals("Malenia", guide.topic)
        assertEquals("anthropic", guide.providerId)
        assertEquals(1, guide.versions.size)
        assertEquals(100, guide.createdAt)
        assertTrue(guide.followUps.isEmpty())
        assertTrue(guide.summaryOk())
    }

    @Test
    fun followUpRevisionAddsVersionAndClearsChecks() {
        val first = session.merge(null, request(), result("# Guide v1"), now = 100).copy(checkedSteps = setOf(0, 1))
        val revised = session.merge(first, request(followUp = "Use magic build"), result("# Guide v2\n## Prep"), now = 200)
        assertEquals(2, revised.versions.size)
        assertEquals("# Guide v2\n## Prep", revised.latest?.markdown)
        assertTrue(revised.checkedSteps.isEmpty())
        assertTrue(revised.followUps.isEmpty())
        assertEquals(200, revised.updatedAt)
        assertEquals(first.id, revised.id)
    }

    @Test
    fun followUpShortAnswerAddsFollowUp() {
        val first = session.merge(null, request(), result("# Guide v1"), now = 100).copy(checkedSteps = setOf(2))
        val frame = CopilotFrame("AAAA", 10, 10)
        val answered = session.merge(first, request(followUp = "Where is the grace?", frame = frame), result("North of the lift."), now = 300)
        assertEquals(1, answered.versions.size)
        assertEquals(setOf(2), answered.checkedSteps)
        assertEquals(GuideFollowUp("Where is the grace?", "North of the lift.", true, 300), answered.followUps.single())
    }

    @Test
    fun buildRequestCarriesLatestGuideAndRecentFollowUps() {
        var guide = session.merge(null, request(), result("# Guide v1"), now = 1)
        repeat(6) { i -> guide = session.merge(guide, request(followUp = "q$i"), result("a$i"), now = 10L + i) }
        val req = session.buildRequest(config, guide, "Malenia", "Elden Ring", true, "English", sections, GuideDepth.HIGH, false, "next?", null)
        assertEquals("# Guide v1", req.priorGuide)
        assertEquals(8, req.priorFollowUps.size)
        assertEquals(CopilotTurn(CopilotTurn.Role.USER, "q2"), req.priorFollowUps.first())
        assertEquals(CopilotTurn(CopilotTurn.Role.ASSISTANT, "a5"), req.priorFollowUps.last())
        assertTrue(GuidePrompts.userMessage(req).endsWith("Follow-up: next?"))

        val fresh = session.buildRequest(config, guide, "Malenia", null, true, "English", sections, GuideDepth.LOW, true, null, null)
        assertNull(fresh.priorGuide)
        assertTrue(fresh.priorFollowUps.isEmpty())
        assertEquals("Game: unknown\nTopic: Malenia", GuidePrompts.userMessage(fresh))
    }

    @Test
    fun guideJsonRoundTrip() {
        val guide = session.merge(null, request(), result("# Guide v1"), now = 100)
            .let { session.merge(it, request(followUp = "q"), result("a"), now = 150) }
            .copy(checkedSteps = setOf(3, 1))
        val decoded = GuideJson.decodeFromString(GuideJson.encodeToString(guide))
        assertEquals(guide, decoded)
        val index = listOf(guide.toSummary())
        assertEquals(index, GuideJson.decodeIndexFromString(GuideJson.encodeIndex(index).toString()))
        assertNull(GuideJson.decodeFromString("{broken"))
        assertNull(GuideJson.decodeFromString("""{"id":"x","topic":"t","versions":[]}"""))
    }

    @Test
    fun routerPicksProtocol() {
        assertEquals(GuideProtocol.MESSAGES, GuideClientRouter.protocolOf(config))
        assertEquals(GuideProtocol.MESSAGES, GuideClientRouter.protocolOf(config.copy(provider = CopilotProvider.DEEPSEEK)))
        assertEquals(GuideProtocol.GEMINI, GuideClientRouter.protocolOf(config.copy(provider = CopilotProvider.GOOGLE)))
        val openai = config.copy(provider = CopilotProvider.OPENAI_COMPAT, baseUrl = "https://api.openai.com/v1/")
        assertEquals(GuideProtocol.RESPONSES, GuideClientRouter.protocolOf(openai))
        assertEquals(GuideProtocol.PLAIN, GuideClientRouter.protocolOf(openai.copy(baseUrl = "https://openrouter.ai/api/v1/")))
        assertEquals(GuideProtocol.PLAIN, GuideClientRouter.protocolOf(openai.copy(baseUrl = "not a url")))
    }

    private fun Guide.summaryOk(): Boolean = toSummary().let { it.id == id && it.searched && it.updatedAt == updatedAt }
}
