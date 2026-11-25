package com.kon.myaacapp.service.backup

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kon.myaacapp.BuildConfig
import com.kon.myaacapp.app.MyApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DriveBackupUploadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "DriveUploadWorker"
        const val UNIQUE_WORK_NAME = "myaac_drive_backup_upload"

        @VisibleForTesting
        internal var overrideGoogleDriveBackupManagerForTesting: GoogleDriveBackupManager? = null

        fun enqueue(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()

                val request = OneTimeWorkRequestBuilder<DriveBackupUploadWorker>()
                    .setConstraints(constraints)
                    .build()

                WorkManager.getInstance(context).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
                Log.d(TAG, "Enqueued background Drive backup upload work")
            }.onFailure { err ->
                Log.w(TAG, "WorkManager enqueue failed (e.g. running in test without WorkManager): ${err.message}")
            }
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!BuildConfig.DEBUG) {
            return@withContext Result.success()
        }

        try {
            val manager = overrideGoogleDriveBackupManagerForTesting ?: run {
                val app = applicationContext as? MyApplication ?: return@withContext Result.failure()
                app.appContainer.googleDriveBackupManager
            }

            val uploadResult = manager.uploadPendingSnapshotInternal()
            if (uploadResult.isSuccess) {
                Result.success()
            } else {
                val error = uploadResult.exceptionOrNull()
                Log.w(TAG, "Drive upload failed, checking retryability: ${error?.message}")
                if (manager.isRetryableError(error)) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Drive upload worker threw exception", e)
            Result.retry()
        }
    }
}
