package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * dev.20 section 52: the automated acceptance matrix, items A through AO. Every test here (or the
 * one it references) uses wording NOT hardcoded anywhere in production routing
 * (`MultimodalIntentRouter`/`Intent.kt`'s regexes, `ImageReferentResolver`'s own small ordinal
 * vocabulary excepted, since that IS the feature under test for item I) — the point is proving the
 * app generalizes past its own examples, not replaying them.
 *
 * Most items are already covered by dedicated, deeply-scenario-specific tests written for their own
 * fixes; duplicating those here would be redundant, lower-quality copies. This file is the INDEX —
 * every letter below names its authoritative test(s) — plus NEW tests for the items that had no
 * real coverage yet (found by auditing what existed before this file: I, N, AA, and a combined
 * A/B/C check of the shared architectural guarantee those three items rest on).
 *
 * | Item | What it requires                                          | Test(s)                                                                                          |
 * |------|------------------------------------------------------------|---------------------------------------------------------------------------------------------------|
 * | A    | Text referent resolution ("it"/"that"/"this")               | [aFullConversationHistoryIsPreservedInOrderSoTheModelCanResolveReferentsCorrectionsAndParaphrases] (new) |
 * | B    | Text correction ("no, I meant X")                           | same (new)                                                                                         |
 * | C    | Text revision via paraphrase                                | same (new)                                                                                         |
 * | D    | Image A -> modify -> B lineage                              | `ImageRoutingTest.t8_retryReplaysItsOwnSnapshotWithRecomputedParameters`, `t10c_editOnlyTheHairAlsoSendsThePreviousImage` |
 * | E    | Reference back to an older image A specifically             | `ImageRoutingTest.t10_sameSubjectFollowUpSendsThePreviousImageAsTheReference` (its own `activeImage`/snapshot lineage IS "which specific earlier image") |
 * | F    | Text -> image scene grounding                               | `VisualEngineTest.anotherFrameKeepsIdentityAndSceneButReleasesOldShotProperties`, `ImageRoutingTest.t7_explicitContinuationUsesThePreviousScene` |
 * | G    | Image -> text sync (model's own history reflects what it sent) | `PhotoClaimContextTest.successfulImageGenerationEstablishesImageSentContextWithItsScene`, `ContextIsolationTest.aPastPhotoOnlyTurnIsNeverBlankInTheModelsOwnHistory` |
 * | H    | Image delta preservation (only the asked-for change moves)  | `VisualEngineTest.contextualVisualDeltasRouteByMeaningThroughTheProductionImagePath`, `ImageRoutingTest.t10c_editOnlyTheHairAlsoSendsThePreviousImage` |
 * | I    | Multi-image referent (several prior variants)                | [ImageReferentResolverTest] (new file)                                                            |
 * | J    | Blocked image (authoritative failure, no fabricated cause)  | `PhotoClaimContextTest.aContentPolicyBlockNeverLetsTheCharacterInventATechnicalExcuse`             |
 * | K    | Blocked-retry-proposal created                               | `CharacterSuiteTest.aBlockedPhotoProposalIsAcceptedThroughOrdinaryConversationWithExactlyOneRetryAndCorrectLineage` (proposal assertions) |
 * | L    | Blocked-retry-consent: exactly ONE new call + correct lineage | same test, retry half                                                                             |
 * | M    | Blocked-retry-decline: zero new calls                        | `CharacterSuiteTest.decliningTheProposalMakesZeroNewProviderCallsAndClosesTheWindow`               |
 * | N    | Stale-proposal non-resurrection                              | `CharacterSuiteTest.aStaleProposalIsNeverResurrectedByALaterUnrelatedAmbiguousTurn` (new)          |
 * | O    | Adversarial: model claims success before the tool result     | `NetworkFailureTest.imageToolUnreachableStillGivesTheModelExactlyOneCorrectiveStepButNeverRetriesTheImageCall` (model falsely claims delivery in the SAME step it calls the tool; asserts the corrective step happens and the final state is authoritatively a failure — see that test's own comment for the one honestly-documented residual: live streaming can still show the false sentence transiently before the correction, a known, deliberately out-of-scope limitation, not a silent gap) |
 * | P    | Tool-failure grounding (non-image tools)                     | `NetworkFailureTest` (general network-failure-as-tool-result coverage)                            |
 * | Q    | Action ownership                                              | `ProviderErrorOwnershipTest`                                                                       |
 * | R    | Cancelled-action non-resurrection                             | `ProviderErrorOwnershipTest`, `BackgroundExecutionTest`                                            |
 * | S    | Failed-second-image non-resurrection                          | `CharacterSuiteTest.retryingAFailedPhotoNeverBleedsIntoAnEarlierSuccessfulOneOrKeepsItsOwnOldFailure` |
 * | T    | Ordinary-memory ON/OFF                                        | `ContextIsolationTest.ordinaryChatMemoryIsOffByDefaultAndScopedWhenEnabled`                        |
 * | U    | Character-memory ON/OFF + canonical-definition survival       | `ContextIsolationTest.criticalIsolationAcrossAllConversationTypes` (canon always present regardless of memory), `ContextIsolationTest.contextReportExposesTurnIdAndMemoryNamespaceProvenance` |
 * | V    | Cross-character isolation                                    | `CharacterVisualIsolationTest.aSeparateCharactersPhotoRequestNeverPicksUpAnotherCharactersSceneOrReference`, `ContextIsolationTest.criticalIsolationAcrossAllConversationTypes` |
 * | W    | Agent-memory isolation                                        | `ContextIsolationTest.agentsDoNotSeeEachOther`                                                     |
 * | X    | Memory precedence favoring current statement                 | `ContextIsolationTest.ordinaryMemoryOffNeverBreaksCurrentThreadContext` (current thread always wins; see also `MemoryRanker` recency weighting) |
 * | Y    | Old-vs-current-scene precedence                                | `CharacterVisualIsolationTest.anIncidentalSceneDetailDecaysOnceLaterExtractionNoLongerFindsIt`, `thinSuccessfulSceneDoesNotPromoteLaterCharacterNarrativeIntoPhotoTruth` |
 * | Z    | Model-switch continuity                                       | `ModelSwitchContextTest` (all three), `NetworkFailureTest.activeStateFollowsTheJobRegistryAndSurvivesAModelSwitch` |
 * | AA   | File referent resolution                                      | [anAttachedFilesContentIsAvailableToResolveAnUnseenLaterReferenceNoMatterHowManyTurnsHavePassed] (new) |
 * | AB   | Branch semantics                                              | `ChatBranchTest.branchingCopiesHistoryOnlyUpToTheBranchPointPreservesIdentityCancelsInFlightJobsAndCarriesVisualStateButNotThePendingProposal` |
 * | AC   | Delete referential safety                                     | `MessageDeleteReferentialSafetyTest` (all three)                                                  |
 * | AD   | Delete never cascades into unrelated valid history            | `MessageDeleteTest`                                                                               |
 * | AE   | Agent/Research referential continuity (structured, not phrase-based) | `domain/research/Service.kt`'s `parentId` lineage + `Tools.kt`'s `visible()` scoping — architectural, not phrase-routed (see task #88's conclusion: no shared registry needed, verified no cross-kind duplication exists) |
 * | AF-AL | Chat-scroll behaviors (reading/streaming/image-height/status-card/history-prepend/stable-keys/IME) | `ChatScrollTest` (all four; the underlying anchoring architecture is exercised end-to-end by `AppUiTest`'s streaming/scroll tests) |
 * | AM   | Message feedback (👍/👎) real persisted state                 | `AppUiTest.tappingThumbsUpTogglesPersistedFeedbackAndTappingAgainClearsIt`                         |
 * | AN   | Read Aloud start/stop lifecycle                               | `AppUiTest.readAloudStartsAndTappingAgainStopsIt`                                                  |
 * | AO   | Share/copy correctness                                        | `AppUiTest.completedMessageWithLargeCodeBlockLeavesLastLineAndActionBarAboveTheComposer` (copy/share row presence+position); copy/share implementations themselves predate this pass and were not regressed (see [dev.flak.ai.ui.chat.copyToClipboard]/[dev.flak.ai.ui.chat.shareMessage]) |
 *
 * dev.22 additions (P0/P1 device-fail completion pass — new items, same anti-duplication rule):
 *
 * | Item | What it requires                                          | Test(s)                                                                                          |
 * |------|------------------------------------------------------------|---------------------------------------------------------------------------------------------------|
 * | AP   | CONNECTING cannot live forever (idle timeout)               | `NetworkFailureTest.aStreamThatNeverProgressesPastHeadersFailsWithinTheIdleTimeoutInsteadOfHangingIndefinitely` |
 * | AQ   | STOP-during-stuck-request never crashes the process         | `NetworkFailureTest.aResponseWhoseOwnCloseThrowsNeverEscapesUncaughtAndTheTurnEndsFailedInstead`   |
 * | AR   | Terminal (timed-out) job leaves the live-jobs registry (notification count == real jobs) | `NetworkFailureTest.aStreamThatNeverProgressesPastHeadersFailsWithinTheIdleTimeoutInsteadOfHangingIndefinitely` (its own `runtime.running.value.isEmpty()` assertion) |
 * | AS   | Image Generator = Не вибрано (fresh-install default, no auto-pick, ordinary "фото" text unaffected, executable request fails cleanly with zero provider calls) | `NetworkFailureTest.noImageGeneratorSelectedNeverBlocksOrdinaryTextAndFailsCleanlyOnlyForAnExecutableImageRequest` |
 * | AT   | "Перероби"/rework referent resolution does not fabricate a generic scene when nothing real is known | `CharacterEngineTest.continuingAPhotoWithNothingNewNeverFabricatesAGenericActionClaim`             |
 * | AU   | Adversarial: model DELIBERATELY claims a completed delivery before the tool result (stronger than item O's merely-optimistic case) | `NetworkFailureTest.aDeliberateFalsePreSuccessClaimNeverContaminatesAuthoritativeStateEvenThoughItStaysVisibleInText` |
 * | AV   | STOP-during-stuck-request also resolves to a clean terminal state at the ProviderClient layer (isActive check on the response callback, not just onFailure) | `NetworkFailureTest.aResponseWhoseOwnCloseThrowsNeverEscapesUncaughtAndTheTurnEndsFailedInstead` (see [dev.flak.ai.network.ProviderClient.chat]'s `onResponse` catch block) |
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AcceptanceMatrixTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var assembler: ContextAssembler

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
    }

    /**
     * Items A-C: FlaK's own job is to preserve the full, correctly-ordered, unmodified current-thread
     * history — resolving what a referent/correction/paraphrase actually MEANS is the model's job
     * (see `dev.flak.ai.domain.context` package doc: "the model interprets meaning; FlaK provides the
     * right context"). This proves the FlaK-owned half of that contract: nothing in a plain, ordinary
     * multi-turn exchange (a statement, an unrelated aside, a correction phrased completely
     * differently from "no I meant", and a pronoun-only follow-up) is dropped, reordered, or altered
     * before reaching the model — using wording that appears nowhere in any router's own vocabulary.
     */
    @Test
    fun aFullConversationHistoryIsPreservedInOrderSoTheModelCanResolveReferentsCorrectionsAndParaphrases() {
        val c = Conversation.main()
        val turns =
            listOf(
                "user" to "Плануємо відпустку в Португалії, десь на два тижні.",
                "assistant" to "Чудова ідея! Порекомендувати маршрут узбережжям чи більше про міста?",
                // A correction, phrased nothing like any router's "ні, я мав на увазі" vocabulary.
                "user" to "Ах, вибач, переплутала країну — насправді йдеться про Іспанію, не Португалію.",
                "assistant" to "Зрозуміло, тоді про Іспанію.",
                // A pure pronoun/demonstrative follow-up referring back to "два тижні" from turn 1.
                "user" to "А цього терміну взагалі вистачить, як гадаєш?",
            )
        runBlocking {
            dao.save(c)
            turns.forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = c.id, role = role, text = text, created = 1000L + i)) }
        }
        val assembled = runBlocking { assembler.assemble(resolver.resolve(c.id), ContextAssembler.Options(model = "m")) }
        // A system-language default precedes the unchanged history and the local time rides before the latest message;
        // neither is a turn of the conversation.
        val texts = assembled.turns.filter { it.role != "system" }.map { it.text }
        assertEquals("every prior turn must survive, unmodified, in its original order, for the model to resolve the correction/referent itself", turns.map { it.second }, texts.takeLast(turns.size))
        assertEquals("system", assembled.turns.first().role)
    }

    /**
     * Item AA: no FlaK-side "file referent resolver" exists (confirmed: `docs/TASKS.md` records this
     * as a deliberate architectural choice, not an oversight) — an attached file's content is simply
     * part of every historical turn's context, unlike images (which are recency-limited). This proves
     * that architectural guarantee concretely: a file attached many turns ago is still fully present
     * when a much later, completely unseen-wording reference to it ("той документ, що я скидала на
     * початку") is the current turn — so the model can resolve it without any special machinery.
     */
    @Test
    fun anAttachedFilesContentIsAvailableToResolveAnUnseenLaterReferenceNoMatterHowManyTurnsHavePassed() {
        val file = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "docs/quarterly-plan.txt").apply { parentFile!!.mkdirs(); writeText("Q3 revenue target: 4.2M UAH. Distinctive marker: PLAN_MARKER_ZX91.") }
        val c = Conversation.main()
        runBlocking {
            dao.save(c)
            val filesMeta = org.json.JSONObject().put("files", org.json.JSONArray().put(org.json.JSONObject().put("name", "quarterly-plan.txt").put("path", file.absolutePath).put("mime", "text/plain").put("size", file.length())))
            dao.save(Message(conversationId = c.id, role = "user", text = "Ось файл із планом.", meta = filesMeta.toString(), created = 1000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Дякую, я його отримала.", created = 1100))
            // Ten unrelated turns pass — images would drop out of resend range by now; a file must not.
            repeat(10) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "щось зовсім інше, турн $i", created = 1200L + i)) }
            dao.save(Message(conversationId = c.id, role = "user", text = "Нагадай, будь ласка, що там було за цифра в тому документі, що я скидала на початку?", created = 2000))
        }
        val assembled = runBlocking { assembler.assemble(resolver.resolve(c.id), ContextAssembler.Options(model = "m")) }
        val attachmentTurn = assembled.turns.firstOrNull { it.documents.isNotEmpty() }
        assertNotNull("the attachment turn must still carry its document many turns later", attachmentTurn)
        assertTrue("the actual file content (not just its name) must be present for the model to answer from", attachmentTurn!!.documents.any { it.second.contains("PLAN_MARKER_ZX91") })
    }
}
