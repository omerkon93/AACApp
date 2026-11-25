package com.kon.myaacapp.service.backup

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.kon.myaacapp.BuildConfig
import com.kon.myaacapp.app.MyApplication
import com.kon.myaacapp.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class AutomaticBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        @VisibleForTesting
        internal var overrideDependenciesForTesting: Pair<AutomaticBackupManager, SettingsRepository>? = null
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!BuildConfig.DEBUG) {
            return@withContext Result.success()
        }

        try {
            val overridden = overrideDependenciesForTesting
            val backupManager: AutomaticBackupManager
            val settingsRepository: SettingsRepository

            if (overridden != null) {
                backupManager = overridden.first
                settingsRepository = overridden.second
            } else {
                val app = applicationContext as? MyApplication
                    ?: return@withContext Result.failure()
                backupManager = app.appContainer.automaticBackupManager
                settingsRepository = app.appContainer.settingsRepository
            }

            val isEnabled = settingsRepository.automaticBackupsEnabledFlow.first()
            if (!isEnabled) {
                Log.d("AutoBackupWorker", "Automatic backups are disabled; skipping scheduled backup.")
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
