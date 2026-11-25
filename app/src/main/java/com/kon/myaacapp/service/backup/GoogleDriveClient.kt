package com.kon.myaacapp.service.backup

import java.io.File

data class DriveSnapshotMetadata(
    val fileId: String,
    val fileName: String,
    val fingerprint: String?,
    val timestampEpochMs: Long,
    val sizeBytes: Long,
    val createdTimeEpochMs: Long,
)

interface GoogleDriveClient {
    suspend fun getAccountEmail(): String?
    suspend fun setAccountEmail(email: String?)
    suspend fun listSnapshots(): Result<List<DriveSnapshotMetadata>>
    suspend fun uploadSnapshot(
        file: File,
        fileName: String,
        fingerprint: String,
        timestampEpochMs: Long,
    ): Result<DriveSnapshotMetadata>
    suspend fun downloadSnapshot(fileId: String, destinationFile: File): Result<Unit>
    suspend fun deleteSnapshot(fileId: String): Result<Unit>
    suspend fun signOut(): Result<Unit>
}
