package org.siloserver.silo.common.diagnostics

import kotlin.test.assertNull
import org.siloserver.silo.network.api.HostedDiagnosticsAvailability
import org.siloserver.silo.network.api.HostedDiagnosticsCapabilities
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.siloserver.silo.model.server.AccountEntry

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsSettingsStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val bindingA = DiagnosticsBinding("server-a", "user-1")
    private val bindingB = DiagnosticsBinding("server-b", "user-1")

    @Test
    fun defaultsToAskAndNoticeBumpDemotesAlwaysButNotNever() = runTest {
        val store = newStore()

        assertEquals(DiagnosticsConsentMode.ASK, store.consent(bindingA, currentNoticeVersion = 1).mode)
        assertFalse(store.debugLogging())

        store.setConsent(bindingA, DiagnosticsConsentMode.ALWAYS, noticeVersion = 1)
        assertEquals(DiagnosticsConsentMode.ALWAYS, store.consent(bindingA, 1).mode)
        assertEquals(DiagnosticsConsentMode.ASK, store.consent(bindingA, 2).mode)

        store.setConsent(bindingA, DiagnosticsConsentMode.NEVER, noticeVersion = 2)
        assertEquals(DiagnosticsConsentMode.NEVER, store.consent(bindingA, 3).mode)
    }

    @Test
    fun consentIsBindingScopedAndDebugLoggingIsDeviceScoped() = runTest {
        val store = newStore()
        store.setConsent(bindingA, DiagnosticsConsentMode.ALWAYS, noticeVersion = 4)
        store.setDebugLogging(enabled = true)

        assertEquals(DiagnosticsConsentMode.ALWAYS, store.consent(bindingA, 4).mode)
        assertTrue(store.debugLogging())
        assertEquals(DiagnosticsConsentMode.ASK, store.consent(bindingB, 4).mode)
        assertTrue(store.debugLogging())
    }

    @Test
    fun freshInstallUsesMySiloServerForSettingsAndUploadPolicy() = runTest {
        val store = newStore()
        val selfHostedReport = PendingReportBinding(
            serverInstanceId = bindingA.serverInstanceId,
            accountUserId = bindingA.accountUserId,
            ownershipGeneration = 1,
            destinationKind = DiagnosticsDestinationKind.SELF_HOSTED,
        )
        val hostedReport = selfHostedReport.copy(destinationKind = DiagnosticsDestinationKind.HOSTED)

        assertEquals(DiagnosticsDestinationKind.SELF_HOSTED, store.destinationKind())
        assertTrue(store.permitsUpload(selfHostedReport, noticeVersion = 1, requireAlwaysConsent = false))
        assertFalse(store.permitsUpload(hostedReport, noticeVersion = 1, requireAlwaysConsent = false))
        assertFalse(store.permitsUpload(selfHostedReport, noticeVersion = 1, requireAlwaysConsent = true))
    }

    @Test
    fun upgradeMigratesSavedHostedDestinationOnceAndRemembersLaterChoices() = runTest {
        val file = File(temporaryFolder.root, "diagnostics-upgrade.preferences_pb")
        val oldScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val oldData = PreferenceDataStoreFactory.create(scope = oldScope) { file }
        val oldStore = DiagnosticsSettingsStore(oldData, NoOpBindingPurger)
        oldData.edit {
            it[stringPreferencesKey("diagnostics.device.destination_kind")] = DiagnosticsDestinationKind.HOSTED.name
        }
        val account = AccountEntry("account-a", "local-a")
        oldStore.setConsent(bindingA, DiagnosticsConsentMode.NEVER, noticeVersion = 1)
        oldScope.coroutineContext.job.cancelAndJoin()

        val migrations = listOf(DiagnosticsSettingsStore.ServerDestinationMigration)
        val upgradeScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val upgradedData = PreferenceDataStoreFactory.create(migrations = migrations, scope = upgradeScope) { file }
        val upgradedStore = DiagnosticsSettingsStore(upgradedData, NoOpBindingPurger, activeAccount = { account })
        assertEquals(DiagnosticsDestinationKind.SELF_HOSTED, upgradedStore.destinationKind())
        assertNull(upgradedStore.explicitDestinationKind())
        assertEquals(DiagnosticsConsentMode.NEVER, upgradedStore.consent(bindingA, 1).mode)
        upgradedStore.setDestinationKind(DiagnosticsDestinationKind.HOSTED)
        upgradeScope.coroutineContext.job.cancelAndJoin()

        val reopenedData = PreferenceDataStoreFactory.create(migrations = migrations, scope = backgroundScope) { file }
        val reopenedStore = DiagnosticsSettingsStore(reopenedData, NoOpBindingPurger, activeAccount = { account })
        assertEquals(DiagnosticsDestinationKind.HOSTED, reopenedStore.destinationKind())
    }

    @Test
    fun hostedCapabilitiesAreCachedIndependentlyOfTheDestination() = runTest {
        val store = newStore()
        val capabilities = HostedDiagnosticsCapabilities(
            status = HostedDiagnosticsAvailability.AVAILABLE,
            collectorId = HOSTED_DIAGNOSTICS_COLLECTOR_ID,
            acceptedSchemaVersions = listOf(1),
            maxBundleBytes = 10L * 1_024 * 1_024,
            maxManifestBytes = 64L * 1_024,
            retentionDays = HOSTED_DIAGNOSTICS_RETENTION_DAYS,
            consentNoticeVersion = 1,
        )

        store.cacheHostedCapabilities(capabilities)
        assertEquals(capabilities, store.hostedCapabilities())
    }

    @Test
    fun corruptIndexesFailClosedThenRepairWithoutPermanentlyBlockingConsent() = runTest {
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            temporaryFolder.newFile("diagnostics-corrupt-index.preferences_pb")
        }
        dataStore.edit { preferences ->
            preferences[stringPreferencesKey("diagnostics.erasure_pending")] = "not-json"
            preferences[stringPreferencesKey("diagnostics.binding_index")] = "not-json"
        }
        var allEvidencePurges = 0
        val store = DiagnosticsSettingsStore(
            dataStore = dataStore,
            bindingPurger = NoOpBindingPurger,
            allEvidencePurger = DiagnosticsAllEvidencePurger { includeLiveCapture ->
                assertTrue(includeLiveCapture)
                allEvidencePurges += 1
            },
        )
        val pending = PendingReportBinding(
            serverInstanceId = bindingA.serverInstanceId,
            accountUserId = bindingA.accountUserId,
            ownershipGeneration = 1,
            destinationKind = DiagnosticsDestinationKind.SELF_HOSTED,
        )

        assertFalse(store.permitsUpload(pending, noticeVersion = 1, requireAlwaysConsent = false))
        assertTrue(store.bindingsForLocalServer("local-a").isEmpty())

        store.setConsent(bindingA, DiagnosticsConsentMode.ASK, noticeVersion = 1)

        assertEquals(1, allEvidencePurges)
        assertTrue(store.pendingErasureBindings().isEmpty())
        assertTrue(store.permitsUpload(pending, noticeVersion = 1, requireAlwaysConsent = false))
    }

    private fun newStore(): DiagnosticsSettingsStore {
        val scope = TestScope(UnconfinedTestDispatcher())
        val dataStore = PreferenceDataStoreFactory.create(
            migrations = listOf(DiagnosticsSettingsStore.ServerDestinationMigration),
            scope = scope,
        ) {
            temporaryFolder.newFile("diagnostics-${System.nanoTime()}.preferences_pb")
        }
        return DiagnosticsSettingsStore(
            dataStore,
            NoOpBindingPurger,
            activeAccount = { AccountEntry("account-a", "local-a") },
        )
    }

    private companion object {
        val NoOpBindingPurger = DiagnosticsBindingPurger { _, _ -> }
    }
}
