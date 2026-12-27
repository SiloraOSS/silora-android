package org.siloserver.silo.tv.dvr

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One bounded guide check per owner. The worker cannot obtain provider credentials from its input. */
class DvrGuideWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork() = withContext(Dispatchers.IO) {
        val runtime = DvrRuntime.current ?: return@withContext Result.retry()
        if (!runtime.recordingsEnabled.value) return@withContext Result.success()
        try {
            val key = inputData.getString(OWNER)
            val owner = runtime.repository.owners().firstOrNull { it.key == key }
                ?: return@withContext Result.success()
            runtime.reconcileGuide(owner, refresh = true)
            Result.success()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    internal companion object {
        private const val OWNER = "owner"
        private fun name(owner: DvrOwner) = "dvr-guide-${owner.key}"

        fun schedule(context: Context, owner: DvrOwner, at: Long, keepExisting: Boolean) {
            val work = OneTimeWorkRequestBuilder<DvrGuideWork>()
                .setInputData(workDataOf(OWNER to owner.key))
                .setInitialDelay((at - dvrNow()).coerceAtLeast(30), TimeUnit.SECONDS)
                .build()
            // The application initializer also runs when WorkManager starts this process.
            // Passive reconstruction must never replace the due worker that woke it.
            val policy = if (keepExisting) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork(name(owner), policy, work)
        }

        fun cancel(context: Context, owner: DvrOwner) {
            WorkManager.getInstance(context).cancelUniqueWork(name(owner))
        }

        fun cancelAll(context: Context) {
            // WorkManager tags every request with its worker class, including pre-switch work.
            WorkManager.getInstance(context).cancelAllWorkByTag(DvrGuideWork::class.java.name)
        }
    }
}
