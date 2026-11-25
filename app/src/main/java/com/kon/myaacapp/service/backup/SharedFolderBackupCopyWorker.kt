package com.kon.myaacapp.service.backup

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kon.myaacapp.BuildConfig
import com.kon.myaacapp.app.MyApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class SharedFolderBackupCopyWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "SharedFolderCopyWorker"
        const val WORK_NAME = "myaac_shared_folder_backup_copy"

        @VisibleForTesting
        internal var overrideSharedFolderBackupManagerForTesting: SharedFolderBackupManager? = null

        fun enqueue(context: Context) {
            if (!BuildConfig.DEBUG) return

            runCatching {
                val request = OneTimeWorkRequestBuilder<SharedFolderBackupCopyWorker>()
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        15,
                        TimeUnit.SECONDS,
                    )
                    .build()

                WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }.onFailure { err ->
                Log.d(TAG, "WorkManager not initialized; skipping worker enqueue: ${err.message}")
            }
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!BuildConfig.DEBUG) {
            return@withContext Result.success()
        }

        try {
            val manager = overrideSharedFolderBackupManagerForTesting ?: run {
                val app = applicationContext as? MyApplication ?: return@withContext Result.failure()
                app.appContainer.sharedFolderBackupManager
            }

            val copyResult = manager.copyPendingSnapshotInternal()
            if (copyResult.isSuccess) {
                Result.success()
            } else {
                val error = copyResult.exceptionOrNull()
                if (manager.isRetryableError(error) && runAttemptCount < 5) {
                    Log.w(TAG, "Retryable error during shared folder copy; scheduling retry", error)
                    Result.retry()
                } else {
                    Log.e(TAG, "Non-retryable error or max retries reached during shared folder copy", error)
                    Result.failure()
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected exception in SharedFolderBackupCopyWorker", e)
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}
