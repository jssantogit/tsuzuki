package tachiyomi.domain.tsuzuki.identity.v2

import java.text.Normalizer
import java.util.Locale

enum class WorkRelation {
    PUBLISHED_LINK,
    COMPOSITE_CORROBORATED,
    UNRESOLVED,
    CONFLICT,
    INCOMPLETE,
}

enum class WorkReason {
    DIRECT_LINK,
    SHARED_PUBLISHED_ID,
    COMPOSITE_IDENTITY,
    INCOMPLETE_OBSERVATION,
    COMPETING_PROVIDER_ID,
    FORMAT_CONFLICT,
    EDITION_CONFLICT,
    YEAR_CONFLICT,
    PERSON_CONFLICT,
    MISSING_INDEPENDENT_FACTS,
    AMBIGUOUS_COMPONENT,
}

data class WorkDecision(
    val candidate: EvidenceRef,
    val relation: WorkRelation,
    val reason: WorkReason,
)

/**
 * A read-only hypothesis, never a database binding or permission to read.
 * Even a confirmed bibliographic relation is not an edition or chapter proof.
 */
data class WorkResolution(
    val anchor: EvidenceRef,
    val decisions: List<WorkDecision>,
    val corroborated: Set<EvidenceRef>,
)

/**
 * Resolve against an explicit anchor, using evidence from arbitrary providers.
 * No rank, popularity, title-only match, majority vote or inferred person link.
 * An unavailable catalog remains unknown instead of becoming negative evidence.
 */
class ResolveWorkEvidence {
    fun execute(replay: EvidenceReplay, anchor: EvidenceRef): WorkResolution {
        val owner = requireNotNull(replay.works.singleOrNull { it.ref == anchor })
        val people = replay.people.associateBy { it.ref }
        val candidates = replay.works.filter { it.ref != anchor }
        val decisions = candidates.associate { it.ref to compare(owner, it, people) }.toMutableMap()
        val admitted = candidates.filter { decisions.getValue(it.ref).relation in positive }
        // Never transitively collapse rivals. Every member must be compatible
        // with the anchor and every other accepted member.
        val component = listOf(owner) + admitted
        val competing = component.groupBy { it.ref.provider }.values.any { it.size > 1 }
        val inconsistent = component.indices.any { i ->
            (i + 1 until component.size).any { j ->
                compare(component[i], component[j], people).relation == WorkRelation.CONFLICT
            }
        }
        val unresolvedRival = candidates.any { candidate ->
            decisions.getValue(candidate.ref).relation != WorkRelation.CONFLICT &&
                candidate !in admitted &&
                admitted.any { it.ref.provider == candidate.ref.provider }
        }
        val lockedConflict = candidates.any { candidate ->
            decisions.getValue(candidate.ref).relation == WorkRelation.CONFLICT &&
                (
                    candidate.ref in owner.publishedLinks || owner.ref in candidate.publishedLinks ||
                        keys(owner).intersect(keys(candidate)).isNotEmpty()
                    )
        }
        val blocked = competing || inconsistent || unresolvedRival || lockedConflict
        if (blocked) {
            admitted.forEach {
                decisions[it.ref] = WorkDecision(it.ref, WorkRelation.UNRESOLVED, WorkReason.AMBIGUOUS_COMPONENT)
            }
        }
        return WorkResolution(
            anchor,
            decisions.values.sortedWith(compareBy({ it.candidate.provider }, { it.candidate.id })),
            if (blocked) emptySet() else admitted.map { it.ref }.toSet(),
        )
    }

    private fun compare(
        a: WorkEvidence,
        b: WorkEvidence,
        people: Map<EvidenceRef, PersonEvidence>,
    ): WorkDecision {
        fun decision(relation: WorkRelation, reason: WorkReason) = WorkDecision(b.ref, relation, reason)
        if (a.state != ObservationState.COMPLETE || b.state != ObservationState.COMPLETE) {
            return decision(WorkRelation.INCOMPLETE, WorkReason.INCOMPLETE_OBSERVATION)
        }
        val combined = keys(a) + keys(b)
        if (combined.groupBy { it.provider }.values.any { it.size > 1 }) {
            return decision(WorkRelation.CONFLICT, WorkReason.COMPETING_PROVIDER_ID)
        }
        if (a.format != WorkFormat.UNKNOWN && b.format != WorkFormat.UNKNOWN && a.format != b.format) {
            return decision(WorkRelation.CONFLICT, WorkReason.FORMAT_CONFLICT)
        }
        if (a.edition != null && b.edition != null && a.edition.provider == b.edition.provider &&
            a.edition != b.edition
        ) {
            return decision(WorkRelation.CONFLICT, WorkReason.EDITION_CONFLICT)
        }
        if (a.startYear != null && b.startYear != null && a.startYear != b.startYear) {
            return decision(WorkRelation.CONFLICT, WorkReason.YEAR_CONFLICT)
        }
        if (a.creditsComplete && b.creditsComplete && comparablePersonConflict(a, b, people)) {
            return decision(WorkRelation.CONFLICT, WorkReason.PERSON_CONFLICT)
        }
        if (a.ref in b.publishedLinks || b.ref in a.publishedLinks) {
            return decision(WorkRelation.PUBLISHED_LINK, WorkReason.DIRECT_LINK)
        }
        if (keys(a).intersect(keys(b)).isNotEmpty()) {
            return decision(WorkRelation.PUBLISHED_LINK, WorkReason.SHARED_PUBLISHED_ID)
        }
        val nativeMatch = a.nativeTitles.map(::nativeKey).intersect(b.nativeTitles.map(::nativeKey).toSet())
            .any { it.isNotBlank() }
        val allCreditsMatched = a.creditsComplete && b.creditsComplete && a.credits.isNotEmpty() &&
            b.credits.isNotEmpty() && a.credits.all { credit ->
                b.credits.count { matches(credit, it, people) } == 1
            } && b.credits.all { credit ->
                a.credits.count { matches(credit, it, people) } == 1
            }
        if (nativeMatch && a.format != WorkFormat.UNKNOWN && a.format == b.format &&
            a.startYear != null && a.startYear == b.startYear && allCreditsMatched
        ) {
            return decision(WorkRelation.COMPOSITE_CORROBORATED, WorkReason.COMPOSITE_IDENTITY)
        }
        return decision(WorkRelation.UNRESOLVED, WorkReason.MISSING_INDEPENDENT_FACTS)
    }

    private fun comparablePersonConflict(
        a: WorkEvidence,
        b: WorkEvidence,
        people: Map<EvidenceRef, PersonEvidence>,
    ): Boolean {
        // A direct person ID is itself a claim. Only complete person details
        // may add independently published crosswalks; never infer from names.
        fun claims(ref: EvidenceRef): Set<EvidenceRef> =
            people[ref]?.takeIf { it.state == ObservationState.COMPLETE }?.publishedLinks.orEmpty() + ref

        return CreditRole.entries.any { role ->
            val left = a.credits.filter { it.role == role }.mapNotNull { it.person }.distinct()
            val right = b.credits.filter { it.role == role }.mapNotNull { it.person }.distinct()
            val l = left.map(::claims)
            val r = right.map(::claims)
            // A contradictory record cannot donate proof even if the work
            // crosswalk is explicit. Do not compare unions of different people.
            val invalid = (l + r).any { ids -> ids.groupBy { it.provider }.values.any { it.size > 1 } }
            val disjoint = l.any { x ->
                r.isNotEmpty() && r.all { y ->
                    val sharedNamespaces = x.map { it.provider }.toSet() intersect y.map { it.provider }.toSet()
                    sharedNamespaces.any { provider ->
                        x.filter { it.provider == provider }.toSet()
                            .intersect(y.filter { it.provider == provider }.toSet()).isEmpty()
                    }
                }
            } || r.any { y ->
                l.isNotEmpty() && l.all { x ->
                    val sharedNamespaces = x.map { it.provider }.toSet() intersect y.map { it.provider }.toSet()
                    sharedNamespaces.any { provider ->
                        x.filter { it.provider == provider }.toSet()
                            .intersect(y.filter { it.provider == provider }.toSet()).isEmpty()
                    }
                }
            }
            // Unknown person IDs in a role can still represent the missing
            // match; complete credit lists are not complete person mappings.
            val allAnchored = a.credits.filter { it.role == role }.all { it.person != null } &&
                b.credits.filter { it.role == role }.all { it.person != null }
            invalid || (allAnchored && disjoint)
        }
    }

    private fun matches(
        left: CreditEvidence,
        right: CreditEvidence,
        people: Map<EvidenceRef, PersonEvidence>,
    ): Boolean {
        if (left.role != right.role) return false
        val a = left.person ?: return false
        val b = right.person ?: return false
        if (a == b) {
            val row = people[a]
            return row == null || (
                row.state == ObservationState.COMPLETE &&
                    (row.publishedLinks + a).groupBy { it.provider }.values.none { it.size > 1 }
                )
        }
        val x = people[a]?.takeIf { it.state == ObservationState.COMPLETE } ?: return false
        val y = people[b]?.takeIf { it.state == ObservationState.COMPLETE } ?: return false
        val first = x.publishedLinks + x.ref
        val second = y.publishedLinks + y.ref
        val combined = first + second
        if (combined.groupBy { it.provider }.values.any { it.size > 1 }) return false
        return first.intersect(second).isNotEmpty()
    }

    private fun keys(work: WorkEvidence): Set<EvidenceRef> = work.publishedLinks + work.ref

    private fun nativeKey(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFC).trim().lowercase(Locale.ROOT)
            .replace(Regex("""\s+"""), " ")

    private companion object {
        val positive = setOf(WorkRelation.PUBLISHED_LINK, WorkRelation.COMPOSITE_CORROBORATED)
    }
}
