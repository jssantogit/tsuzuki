package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CanonicalV2EvidenceTest {
    private val engine = ResolveWorkEvidence()
    private val a = EvidenceRef("mal", EvidenceEntity.WORK, "42")
    private val b = EvidenceRef("kitsu", EvidenceEntity.WORK, "71")
    private val p = EvidenceRef("catalog-person", EvidenceEntity.PERSON, "3")

    private fun work(ref: EvidenceRef) = WorkEvidence(
        ref = ref,
        state = ObservationState.COMPLETE,
        observedAt = 1,
        titles = setOf("Work"),
        nativeTitles = setOf("作品"),
        format = WorkFormat.MANGA,
        startYear = 2020,
        credits = listOf(CreditEvidence(CreditRole.AUTHOR, "Writer", p)),
        creditsComplete = true,
    )

    @Test
    fun `replay round trip preserves explicit composite evidence without synthesizing ids`() {
        val replay = EvidenceReplay(works = listOf(work(a), work(b)))
        val decoded = Json.decodeFromString<EvidenceReplay>(Json.encodeToString(EvidenceReplay.serializer(), replay))
        decoded shouldBe replay
        val result = engine.execute(decoded, a)
        result.corroborated shouldBe setOf(b)
        result.decisions.single().relation shouldBe WorkRelation.COMPOSITE_CORROBORATED
        decoded.works.all { it.publishedLinks.isEmpty() } shouldBe true
    }

    @Test
    fun `same title author spelling and date cannot substitute for person identity`() {
        val left = work(a).copy(credits = listOf(CreditEvidence(CreditRole.AUTHOR, "Writer")))
        val right = work(b).copy(credits = left.credits)
        val result = engine.execute(EvidenceReplay(works = listOf(left, right)), a)
        result.corroborated shouldBe emptySet()
        result.decisions.single().relation shouldBe WorkRelation.UNRESOLVED
    }

    @Test
    fun `provider linked person variants corroborate the same role`() {
        val x = EvidenceRef("mal", EvidenceEntity.PERSON, "10")
        val y = EvidenceRef("kitsu", EvidenceEntity.PERSON, "11")
        val left = work(a).copy(credits = listOf(CreditEvidence(CreditRole.AUTHOR, "Writer A", x)))
        val right = work(b).copy(credits = listOf(CreditEvidence(CreditRole.AUTHOR, "Writer B", y)))
        val people = listOf(
            PersonEvidence(x, ObservationState.COMPLETE, 1, setOf("Writer A"), setOf(y)),
            PersonEvidence(y, ObservationState.COMPLETE, 1, setOf("Writer B")),
        )
        engine.execute(EvidenceReplay(works = listOf(left, right), people = people), a)
            .corroborated shouldBe setOf(b)
        val wrongRole = right.copy(credits = listOf(CreditEvidence(CreditRole.ARTIST, "Writer B", y)))
        engine.execute(EvidenceReplay(works = listOf(left, wrongRole), people = people), a)
            .corroborated shouldBe emptySet()
    }

    @Test
    fun `published crosswalk cannot override contradictory edition or person`() {
        val left = work(a).copy(publishedLinks = setOf(b))
        val format = work(b).copy(format = WorkFormat.NOVEL)
        engine.execute(EvidenceReplay(works = listOf(left, format)), a)
            .decisions.single().reason shouldBe WorkReason.FORMAT_CONFLICT
        val different = work(b).copy(
            credits = listOf(CreditEvidence(CreditRole.AUTHOR, "Different", p.copy(id = "4"))),
        )
        engine.execute(EvidenceReplay(works = listOf(left, different)), a)
            .decisions.single().reason shouldBe WorkReason.PERSON_CONFLICT
    }

    @Test
    fun `conflicting published person crosswalks veto work links even across namespaces`() {
        val x = EvidenceRef("mal", EvidenceEntity.PERSON, "10")
        val y = EvidenceRef("kitsu", EvidenceEntity.PERSON, "11")
        val left = work(a).copy(
            publishedLinks = setOf(b),
            credits = listOf(CreditEvidence(CreditRole.AUTHOR, "Writer A", x)),
        )
        val right = work(b).copy(credits = listOf(CreditEvidence(CreditRole.AUTHOR, "Writer B", y)))
        val people = listOf(
            PersonEvidence(x, ObservationState.COMPLETE, 1, setOf("Writer A"), setOf(y.copy(id = "12"))),
            PersonEvidence(y, ObservationState.COMPLETE, 1, setOf("Writer B")),
        )
        engine.execute(EvidenceReplay(works = listOf(left, right), people = people), a)
            .decisions.single().reason shouldBe WorkReason.PERSON_CONFLICT
    }

    @Test
    fun `one matching staff member cannot hide another contradictory person`() {
        val left = work(a).copy(
            publishedLinks = setOf(b),
            credits = listOf(
                CreditEvidence(CreditRole.AUTHOR, "Writer", p),
                CreditEvidence(CreditRole.AUTHOR, "Second", p.copy(id = "4")),
            ),
        )
        val right = work(b).copy(
            credits = listOf(
                CreditEvidence(CreditRole.AUTHOR, "Writer", p),
                CreditEvidence(CreditRole.AUTHOR, "Other", p.copy(id = "5")),
            ),
        )
        engine.execute(EvidenceReplay(works = listOf(left, right)), a)
            .decisions.single().reason shouldBe WorkReason.PERSON_CONFLICT
        val partialIds = right.copy(credits = listOf(right.credits.first(), CreditEvidence(CreditRole.AUTHOR, "Other")))
        engine.execute(EvidenceReplay(works = listOf(left, partialIds)), a)
            .decisions.single().relation shouldBe WorkRelation.PUBLISHED_LINK
    }

    @Test
    fun `ambiguous person records cannot donate shared person identity`() {
        val person = PersonEvidence(p, ObservationState.COMPLETE, 1, setOf("Writer"), setOf(p.copy(id = "4")))
        val replay = EvidenceReplay(works = listOf(work(a), work(b)), people = listOf(person))
        engine.execute(replay, a).corroborated shouldBe emptySet()
        val partial = person.copy(state = ObservationState.PARTIAL, publishedLinks = emptySet())
        engine.execute(replay.copy(people = listOf(partial)), a).corroborated shouldBe emptySet()
    }

    @Test
    fun `competing linked records cannot be settled by majority`() {
        val rival = b.copy(id = "72")
        val replay = EvidenceReplay(works = listOf(work(a), work(b), work(rival)))
        val result = engine.execute(replay, a)
        result.corroborated shouldBe emptySet()
        result.decisions.all { it.reason == WorkReason.AMBIGUOUS_COMPONENT } shouldBe true
        engine.execute(replay.copy(works = replay.works.reversed()), a) shouldBe result
    }

    @Test
    fun `partial and unavailable remain unknown and never donate links`() {
        val partial = work(b).copy(state = ObservationState.PARTIAL, creditsComplete = false)
        val unavailable = WorkEvidence(b, ObservationState.UNAVAILABLE, 1)
        for (candidate in listOf(partial, unavailable)) {
            val result = engine.execute(EvidenceReplay(works = listOf(work(a), candidate)), a)
            result.corroborated shouldBe emptySet()
            result.decisions.single().relation shouldBe WorkRelation.INCOMPLETE
        }
    }

    @Test
    fun `invalid namespaces and duplicate replay records are rejected`() {
        shouldThrow<IllegalArgumentException> {
            work(a.copy(entity = EvidenceEntity.HID))
        }
        shouldThrow<IllegalArgumentException> {
            EvidenceReplay(works = listOf(work(a), work(a)))
        }
        shouldThrow<IllegalArgumentException> {
            EvidenceReplay(schemaVersion = 2, works = listOf(work(a)))
        }
    }

    @Test
    fun `four providers can contribute independently without requiring all to agree`() {
        val shikimori = EvidenceRef("shikimori", EvidenceEntity.WORK, "42")
        val mu = EvidenceRef("mangaupdates", EvidenceEntity.WORK, "91")
        val replay = EvidenceReplay(
            works = listOf(
                work(a),
                work(b).copy(publishedLinks = setOf(a)),
                work(shikimori),
                WorkEvidence(mu, ObservationState.UNAVAILABLE, 1),
            ),
        )
        val result = engine.execute(replay, a)
        result.corroborated shouldBe setOf(b, shikimori)
        result.decisions.single { it.candidate == mu }.relation shouldBe WorkRelation.INCOMPLETE
    }
}
