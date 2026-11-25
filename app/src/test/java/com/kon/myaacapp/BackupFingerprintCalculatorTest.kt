package com.kon.myaacapp

import com.kon.myaacapp.service.backup.BackupFingerprintCalculator
import com.kon.myaacapp.service.backup.BackupService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupFingerprintCalculatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun identicalContents_differentEntryOrderTimestampsAndCompression_produceSameFingerprint() {
        val entriesForward = listOf(
            "profiles/profile_default.json" to """{"profileId":"default","profileName":"Default","activeLanguageCode":"he"}""".toByteArray(),
            "tiles/he/default_dictionary.json" to """[{"id":"t1","label":"Water","ttsText":"Water"}]""".toByteArray(),
            "images/img_1.png" to byteArrayOf(1, 2, 3, 4, 5, 6),
            "audio_tiles/he/rec_1.wav" to byteArrayOf(10, 20, 30, 40),
            BackupService.BACKUP_MANIFEST_FILE to """{"formatVersion":3,"exportedAtEpochMs":1700000001000,"settings":{"gridColumns":3,"gridRows":5}}""".toByteArray(),
        )

        val entriesReversedAndNormalized = listOf(
            BackupService.BACKUP_MANIFEST_FILE to """{
                "settings": { "gridRows": 5, "gridColumns": 3 },
                "exportedAtEpochMs": 1999999999999,
                "formatVersion": 3
            }""".toByteArray(),
            "audio_tiles/he/rec_1.wav" to byteArrayOf(10, 20, 30, 40),
            "images/img_1.png" to byteArrayOf(1, 2, 3, 4, 5, 6),
            "tiles/he/default_dictionary.json" to """[{"id":"t1","label":"Water","ttsText":"Water"}]""".toByteArray(),
            "profiles/profile_default.json" to """{"profileId":"default","profileName":"Default","activeLanguageCode":"he"}""".toByteArray(),
        )

        val zip1 = createZip(
            name = "zip1.zip",
            entries = entriesForward,
            entryTimestampMs = 1_600_000_000_000L,
            method = ZipEntry.DEFLATED,
            includeDirectoryEntries = false,
        )
        val zip2 = createZip(
            name = "zip2.zip",
            entries = entriesReversedAndNormalized,
            entryTimestampMs = 1_800_000_000_000L,
            method = ZipEntry.STORED,
            includeDirectoryEntries = true,
        )

        val fp1 = BackupFingerprintCalculator.computeZipFingerprint(zip1)
        val fp2 = BackupFingerprintCalculator.computeZipFingerprint(zip2)

        assertEquals(fp1, fp2)
    }

    @Test
    fun unambiguousBoundaries_differentPathContentSplits_produceDifferentFingerprints() {
        val zipA = createZip(
            name = "boundary_a.zip",
            entries = listOf("ab" to "c".toByteArray()),
            entryTimestampMs = 1_700_000_000_000L,
        )
        val zipB = createZip(
            name = "boundary_b.zip",
            entries = listOf("a" to "bc".toByteArray()),
            entryTimestampMs = 1_700_000_000_000L,
        )
        val zipC = createZip(
            name = "boundary_c.zip",
            entries = listOf("a" to "bc".toByteArray(), "d" to "e".toByteArray()),
            entryTimestampMs = 1_700_000_000_000L,
        )
        val zipD = createZip(
            name = "boundary_d.zip",
            entries = listOf("a" to "bcde".toByteArray()),
            entryTimestampMs = 1_700_000_000_000L,
        )

        val fpA = BackupFingerprintCalculator.computeZipFingerprint(zipA)
        val fpB = BackupFingerprintCalculator.computeZipFingerprint(zipB)
        val fpC = BackupFingerprintCalculator.computeZipFingerprint(zipC)
        val fpD = BackupFingerprintCalculator.computeZipFingerprint(zipD)

        assertNotEquals(fpA, fpB)
        assertNotEquals(fpC, fpD)
    }

    @Test
    fun manifestSettingsChange_changesFingerprint() {
        val zip1 = createZip(
            name = "settings1.zip",
            entries = listOf(
                BackupService.BACKUP_MANIFEST_FILE to
                    """{"formatVersion":3,"exportedAtEpochMs":111,"settings":{"gridColumns":3}}""".toByteArray(),
            ),
            entryTimestampMs = 1_700_000_000_000L,
        )
        val zip2 = createZip(
            name = "settings2.zip",
            entries = listOf(
                BackupService.BACKUP_MANIFEST_FILE to
                    """{"formatVersion":3,"exportedAtEpochMs":222,"settings":{"gridColumns":4}}""".toByteArray(),
            ),
            entryTimestampMs = 1_700_000_000_000L,
        )

        assertNotEquals(
            BackupFingerprintCalculator.computeZipFingerprint(zip1),
            BackupFingerprintCalculator.computeZipFingerprint(zip2),
        )
    }

    @Test
    fun streamedLargeEntry_computesDeterministicFingerprint() {
        val largePayload1 = ByteArray(2 * 1024 * 1024) { idx -> (idx % 251).toByte() }
        val largePayload2 = largePayload1.copyOf().apply {
            this[lastIndex] = (this[lastIndex].toInt() xor 0x01).toByte()
        }

        val zip1 = createZip("large1.zip", listOf("images/large.bin" to largePayload1), 1_000L)
        val zip1Copy = createZip("large1_copy.zip", listOf("images/large.bin" to largePayload1), 2_000L)
        val zip2 = createZip("large2.zip", listOf("images/large.bin" to largePayload2), 1_000L)

        assertEquals(
            BackupFingerprintCalculator.computeZipFingerprint(zip1),
            BackupFingerprintCalculator.computeZipFingerprint(zip1Copy),
        )
        assertNotEquals(
            BackupFingerprintCalculator.computeZipFingerprint(zip1),
            BackupFingerprintCalculator.computeZipFingerprint(zip2),
        )
    }

    private fun createZip(
        name: String,
        entries: List<Pair<String, ByteArray>>,
        entryTimestampMs: Long,
        method: Int = ZipEntry.DEFLATED,
        includeDirectoryEntries: Boolean = false,
    ): File {
        val file = tempFolder.newFile(name)
        ZipOutputStream(file.outputStream()).use { zos ->
            if (includeDirectoryEntries) {
                val dir = ZipEntry("profiles/").apply { time = entryTimestampMs }
                zos.putNextEntry(dir)
                zos.closeEntry()
            }
            for ((path, data) in entries) {
                val entry = ZipEntry(path).apply {
                    time = entryTimestampMs
                    this.method = method
                    if (method == ZipEntry.STORED) {
                        size = data.size.toLong()
                        compressedSize = data.size.toLong()
                        crc = CRC32().apply { update(data) }.value
                    }
                }
                zos.putNextEntry(entry)
                zos.write(data)
                zos.closeEntry()
            }
        }
        return file
    }
}
