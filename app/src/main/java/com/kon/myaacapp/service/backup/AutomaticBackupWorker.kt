package com.kon.myaacapp.service.backup

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.kon.myaacapp.app.MyApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

class AutomaticBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private var overrideBackupManagerRef: WeakReference<AutomaticBackupManager>? = null

        @VisibleForTesting
        internal var overrideBackupManagerForTesting: AutomaticBackupManager?
            get() = overrideBackupManagerRef?.get()
            set(value) {
                overrideBackupManagerRef = value?.let(::WeakReference)
            }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val backupManager = overrideBackupManagerForTesting ?: run {
                val app = applicationContext as? MyApplication
                    ?: return@withContext Result.failure()
                app.appContainer.automaticBackupManager
            }

            if (!backupManager.shouldRunScheduledBackup()) {
                Log.d("AutoBackupWorker", "Automatic backups are unavailable; skipping scheduled backup.")
                return@withContext Result.success()
            }

            Log.d("AutoBackupWorker", "Running scheduled automatic backup...")
            val result = backupManager.runBackup(simulateFailure = false)
            if (result.isSuccess) {
                val runResult = result.getOrThrow()
                if (runResult.createdNewSnapshot) {
                    Log.d("AutoBackupWorker", "Scheduled automatic backup created snapshot: ${runResult.snapshot.fileName}")
                } else {
                    Log.d("AutoBackupWorker", "Scheduled automatic backup skipped (no changes since last backup).")
                }
                Result.success()
            } else {
                Log.e("AutoBackupWorker", "Scheduled automatic backup failed: ${result.exceptionOrNull()?.message}")
                Result.retry()
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e("AutoBackupWorker", "Scheduled automatic backup threw exception", e)
            Result.retry()
        }
    }
}
