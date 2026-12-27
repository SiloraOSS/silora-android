package org.siloserver.silo.tv.dvr

import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

internal sealed interface DvrPage {
    data object Library : DvrPage
    data object Setup : DvrPage
    data class Details(val id: String) : DvrPage
    data class Record(val channel: DvrChannel, val program: DvrProgram?) : DvrPage
    data class Schedule(val program: DvrProgram, val series: Boolean = false) : DvrPage
}

/** A playable view is never written back over the full recording index. */
internal data class DvrCheckedMedia(
    val issue: DvrIssue,
    val recording: DvrRecording? = null,
    val damaged: Boolean = false,
)

internal data class DvrReview(
    val airings: List<DvrAiring> = emptyList(),
    val overlaps: List<DvrAiring> = emptyList(),
    val bytes: Long? = null,
    val available: Long? = null,
    val issue: DvrIssue = DvrIssue.None,
    val willSwitch: Boolean = false,
    val autoGuide: Boolean = false,
    val through: Long? = null,
    val changed: Int = 0,
    val minimumBytes: Long = 0,
    val token: DvrReviewToken? = null,
    val otherProfileConflict: Boolean = false,
)

// Keep the existing immutable lists. Growing media indexes and playback
// position updates shouldn't invalidate a review or be retained by the UI.
internal data class DvrReviewState(
    val settings: DvrSettings,
    val airings: List<DvrAiring>,
    val rules: List<DvrRule>,
)

internal fun DvrLibrary.reviewState() = DvrReviewState(settings, airings, rules)

/** The exact schedule seen by the viewer and the effects they reviewed.
 * Compare both again in the serialized write after guide and storage I/O. */
internal class DvrReviewToken(
    before: DvrLibrary,
    proposed: DvrLibrary = before,
    private val aliases: Map<String, Set<String>> = emptyMap(),
    private val guideVersion: Long? = null,
    private val willSwitch: Boolean = false,
) {
    private val original = before.reviewState()
    private val expected = proposed.reviewState()
    private val known = before.airings.mapTo(hashSetOf()) { it.id }

    fun matches(library: DvrLibrary, aliases: Map<String, Set<String>> = this.aliases) =
        original == library.reviewState() && this.aliases == aliases

    private fun sameRow(reviewed: DvrAiring, next: DvrAiring): Boolean {
        if (reviewed == next) return true
        // A new series match gets a random id on each expansion. A stored
        // airing or an explicit edit must always keep its original id.
        if (!reviewed.independent && reviewed.id !in known && next.id !in known)
            return reviewed == next.copy(id = reviewed.id)
        // Record now starts when the viewer confirms, with the same end.
        if (reviewed.immediate && reviewed.pending && next.start in reviewed.start until reviewed.end &&
            (!next.allowSwitch || reviewed.allowSwitch || willSwitch)) {
            return reviewed == next.copy(start = reviewed.start, allowSwitch = reviewed.allowSwitch)
        }
        return false
    }

    fun checked(
        library: DvrLibrary,
        aliases: Map<String, Set<String>>,
        guideVersion: Long?,
        propose: (DvrLibrary) -> DvrLibrary,
    ): DvrLibrary {
        if (!matches(library, aliases) || this.guideVersion != guideVersion) throw DvrFailure(DvrIssue.ReviewChanged)
        val next = propose(library)
        if (expected.settings != next.settings || expected.rules != next.rules ||
            expected.airings.size != next.airings.size ||
            expected.airings.indices.any { !sameRow(expected.airings[it], next.airings[it]) }) {
            throw DvrFailure(DvrIssue.ReviewChanged)
        }
        return next
    }
}

private val noAliases = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

internal interface DvrControls {
    val library: StateFlow<DvrLibrary>
    val recordingsEnabled: StateFlow<Boolean>
    suspend fun setRecordingsEnabled(enabled: Boolean): DvrIssue
    suspend fun hasRecordingPlans(): Boolean
    val pinProtected: Boolean get() = false
    val aliases: StateFlow<Map<String, Set<String>>> get() = noAliases
    fun guideVersion(channel: DvrChannel): Flow<Long> = flowOf(0L)
    val alarmAccess: Boolean
    val pickerAvailable: Boolean
    fun overlap(a: DvrAiring, b: DvrAiring): Boolean =
        a.sharesConnection(b, aliases.value)
    fun openAlarmSettings()
    suspend fun space(destination: DvrDestination): DvrSpace
    suspend fun persist(uri: Uri): DvrIssue
    fun abandon(uri: Uri)
    suspend fun settings(settings: DvrSettings, token: DvrReviewToken? = null): DvrIssue
    suspend fun channels(): List<DvrChannel>
    suspend fun currentTransport(channel: DvrChannel): DvrChannel = channel
    suspend fun search(query: String): List<DvrProgram>
    suspend fun review(airing: DvrAiring): DvrReview
    suspend fun review(rule: DvrRule): DvrReview
    suspend fun review(settings: DvrSettings): DvrReview
    suspend fun save(airing: DvrAiring, token: DvrReviewToken? = null): DvrIssue
    suspend fun save(rule: DvrRule, token: DvrReviewToken? = null): DvrIssue
    suspend fun skip(id: String): DvrIssue
    suspend fun stopRule(id: String): DvrIssue
    suspend fun extend(id: String, end: Long, token: DvrReviewToken? = null): DvrIssue
    suspend fun stop(id: String): DvrIssue
    suspend fun delete(id: String): DvrIssue
    suspend fun inspect(id: String): DvrCheckedMedia
    suspend fun validate(id: String): DvrIssue = inspect(id).issue
    suspend fun retry(id: String): DvrIssue
    suspend fun updateGuide(playlist: String): DvrIssue
}
