package org.siloserver.silo.tv.dvr

import android.net.Uri
import kotlinx.coroutines.flow.StateFlow

internal sealed interface DvrPage {
    data object Library : DvrPage
    data object Setup : DvrPage
    data class Details(val id: String) : DvrPage
    data class Record(val channel: DvrChannel, val program: DvrProgram?) : DvrPage
    data class Schedule(val program: DvrProgram, val series: Boolean = false) : DvrPage
}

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
)

internal interface DvrControls {
    val library: StateFlow<DvrLibrary>
    val alarmAccess: Boolean
    val pickerAvailable: Boolean
    fun overlap(a: DvrAiring, b: DvrAiring): Boolean =
        a.channel.playlist == b.channel.playlist && a.overlaps(b)
    fun openAlarmSettings()
    suspend fun space(destination: DvrDestination): DvrSpace
    suspend fun persist(uri: Uri): DvrIssue
    fun abandon(uri: Uri)
    suspend fun settings(settings: DvrSettings): DvrIssue
    suspend fun channels(): List<DvrChannel>
    suspend fun search(query: String): List<DvrProgram>
    suspend fun review(airing: DvrAiring): DvrReview
    suspend fun review(rule: DvrRule): DvrReview
    suspend fun review(settings: DvrSettings): DvrReview
    suspend fun save(airing: DvrAiring): DvrIssue
    suspend fun save(rule: DvrRule): DvrIssue
    suspend fun skip(id: String): DvrIssue
    suspend fun stopRule(id: String): DvrIssue
    suspend fun extend(id: String, end: Long): DvrIssue
    suspend fun stop(id: String): DvrIssue
    suspend fun delete(id: String): DvrIssue
    suspend fun validate(id: String): DvrIssue
    suspend fun retry(id: String): DvrIssue
    suspend fun updateGuide(playlist: String): DvrIssue
}
