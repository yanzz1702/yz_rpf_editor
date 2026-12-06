package com.shadowquest.pedsstudio.util

import com.shadowquest.pedsstudio.model.PedEntry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object RpfPacker {
    const val MAX_RESOURCE_SIZE_BYTES: Long = 0xfffffffL // harus < 0xfffffff
    const val MAX_SINGLE_FILE_BYTES: Long = 64L * 1024L * 1024L // 64 MiB
    const val MAX_FILES_PER_COLLECTION: Int = 500
    const val MAX_COLLECTION_SIZE_BYTES: Long = 512L * 1024L * 1024L // 512 MiB
    val SUPPORTED_PED_EXTS = setOf("YDD", "YTD", "YFT", "YMT")
    val SUPPORTED_ARCHIVE_EXTS = setOf("ZIP", "RAR", "7Z")

    private val dlcNameRegex = Regex("^[a-z][a-z0-9_]{0,62}$")
    private val modelNameRegex = Regex("^[A-Za-z][A-Za-z0-9_]{0,62}$")

    fun isAsciiOnly(value: String): Boolean =
        value.all { it.code in 32..126 }

    fun isValidDlcName(name: String): Boolean =
        isAsciiOnly(name) && dlcNameRegex.matches(name)

    fun isValidModelName(name: String): Boolean =
        isAsciiOnly(name) && modelNameRegex.matches(name)

    fun isValidResourceSize(sizeBytes: Long): Boolean =
        sizeBytes > 0L && sizeBytes <= MAX_SINGLE_FILE_BYTES && sizeBytes < MAX_RESOURCE_SIZE_BYTES

    fun hasRsc7Header(headerBytes: ByteArray): Boolean {
        if (headerBytes.size < 4) return false
        return headerBytes[0] == 'R'.code.toByte() &&
            headerBytes[1] == 'S'.code.toByte() &&
            headerBytes[2] == 'C'.code.toByte() &&
            headerBytes[3] == '7'.code.toByte()
    }

    fun joaatHash(input: String): UInt {
        val bytes = input.lowercase().toByteArray(StandardCharsets.UTF_8)
        var hash = 0u
        for (b in bytes) {
            hash += b.toUInt()
            hash += (hash shl 10)
            hash = hash xor (hash shr 6)
        }
        hash += (hash shl 3)
        hash = hash xor (hash shr 11)
        hash += (hash shl 15)
        return hash
    }

    fun validatePedEntry(ped: PedEntry): String? {
        if (!isValidModelName(ped.modelName)) {
            return "Ditolak: nama model '${ped.modelName}' tidak valid."
        }
        if (!isAsciiOnly(ped.clipset) || ped.clipset.isBlank()) {
            return "Ditolak: clipset '${ped.modelName}' tidak valid."
        }
        if (ped.files.isEmpty()) {
            return "Ditolak: ped '${ped.modelName}' tidak memiliki berkas aset."
        }

        for (f in ped.files) {
            val ext = f.extension.uppercase()
            if (ext !in SUPPORTED_PED_EXTS) {
                return "Ditolak: format berkas '${f.displayName}' ($ext) tidak didukung."
            }
            if (!isAsciiOnly(f.displayName)) {
                return "Ditolak: nama berkas '${f.displayName}' mengandung karakter non-ASCII."
            }
            if (!isValidResourceSize(f.sizeBytes)) {
                return "Ditolak: ukuran '${f.displayName}' (${f.sizeBytes} B) tidak valid atau >= 0xfffffff byte."
            }
            if (!f.isRsc7Verified) {
                return "Ditolak: '${f.displayName}' bukan format RSC7 yang valid."
            }
        }

        val extsPresent = ped.files.map { it.extension.uppercase() }.toSet()
        val hasModelPath = ped.hasModelFolder || ped.files.any { file ->
            file.relativePath.lowercase().split("/", "\\").contains("model")
        }
        if (ped.streamed || hasModelPath) {
            val missing = mutableListOf<String>()
            if (!hasModelPath) missing.add("folder model")
            if ("YFT" !in extsPresent) missing.add("YFT")
            if ("YMT" !in extsPresent) missing.add("YMT")
            if (missing.isNotEmpty()) {
                return "Ditolak: ped streamed '${ped.modelName}' tidak memenuhi syarat (kurang: ${missing.joinToString(", ")})."
            }
        }

        return null
    }

    fun findDuplicateModelOrHash(items: List<PedEntry>): String? {
        val seenNames = mutableSetOf<String>()
        val seenHashes = mutableMapOf<UInt, String>()

        for (ped in items) {
            val lowerName = ped.modelName.trim().lowercase()
            if (!seenNames.add(lowerName)) {
                return "Ditolak: nama model ganda '${ped.modelName}'."
            }
            val hash = joaatHash(ped.modelName.trim())
            val prevName = seenHashes.put(hash, ped.modelName)
            if (prevName != null) {
                return "Ditolak: hash JOAAT ganda antara '$prevName' dan '${ped.modelName}' (0x${hash.toString(16)})."
            }
        }
        return null
    }

    fun validateBatchForExport(dlcName: String, items: List<PedEntry>): String? {
        val normalizedDlc = dlcName.trim().lowercase()
        if (!isValidDlcName(normalizedDlc)) {
            return "Ditolak: nama DLC '$dlcName' harus 1-63 karakter (mulai huruf, a-z, 0-9, _)."
        }
        if (items.isEmpty()) {
            return "Ditolak: koleksi masih kosong, tidak ada RPF yang bisa dibuat."
        }

        val fileCount = items.sumOf { it.files.size }
        if (fileCount > MAX_FILES_PER_COLLECTION) {
            return "Ditolak: jumlah berkas ($fileCount) melebihi batas maksimal $MAX_FILES_PER_COLLECTION file."
        }
        val fileCount = items.sumOf { it.files.size }
        if (fileCount > MAX_FILES_PER_COLLECTION) {
            return "Ditolak: jumlah berkas ($fileCount) melebihi batas maksimal $MAX_FILES_PER_COLLECTION file."
        }
        val dupError = findDuplicateModelOrHash(items)
        if (dupError != null) return dupError

        var totalBytes = 0L
        for (ped in items) {
            val entryError = validatePedEntry(ped)
            if (entryError != null) return entryError
            for (f in ped.files) {
                totalBytes += f.sizeBytes
                if (totalBytes > MAX_COLLECTION_SIZE_BYTES) {
                    return "Ditolak: total ukuran koleksi melebihi batas 512 MiB."
                }
            }
        }
        return null
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun buildRpfContainer(
        dlcName: String,
        items: List<PedEntry>,
        payloads: Map<String, ByteArray> = emptyMap()
    ): ByteArray {
        val error = validateBatchForExport(dlcName, items)
        require(error == null) { error ?: "Validasi RPF gagal." }

        val normalizedDlc = dlcName.trim().lowercase()
        val entries = items.flatMap { ped ->
            ped.files.map { f ->
                val data = payloads[f.id] ?: ByteArray(0)
                val entryName = if (f.relativePath.isNotBlank()) f.relativePath else f.displayName
                Triple(entryName, f.id, data)
            }
        }

        val namesBuffer = ByteArrayOutputStream()
        val nameOffsets = mutableListOf<Int>()
        for ((entryName, _, _) in entries) {
            nameOffsets.add(namesBuffer.size())
            namesBuffer.write(entryName.toByteArray(StandardCharsets.UTF_8))
            namesBuffer.write(0)
        }
        val namesBytes = namesBuffer.toByteArray()

        // RPF7 header (16 bytes): magic "RPF7", entryCount, namesSize, flags
        val headerSize = 16
        // Tiap entry (16 bytes): nameOffset(Int), joaatHash(UInt->Int), dataOffset(Int), dataSize(Int)
        val entryTableSize = entries.size * 16
        var currentDataOffset = headerSize + entryTableSize + namesBytes.size

        val entryRecords = mutableListOf<IntArray>()
        val payloadOut = ByteArrayOutputStream()
        for ((entryName, _, data) in entries) {
            val nameOff = nameOffsets[entryRecords.size]
            val hashInt = joaatHash(entryName).toInt()
            val dataOff = if (data.isNotEmpty()) currentDataOffset else 0
            entryRecords.add(intArrayOf(nameOff, hashInt, dataOff, data.size))
            if (data.isNotEmpty()) {
                payloadOut.write(data)
                currentDataOffset += data.size
            }
        }

        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            dos.writeBytes("RPF7")
            dos.writeInt(entries.size)
            dos.writeInt(namesBytes.size)
            dos.writeInt(0)
            for (rec in entryRecords) {
                dos.writeInt(rec[0])
                dos.writeInt(rec[1])
                dos.writeInt(rec[2])
                dos.writeInt(rec[3])
            }
            dos.write(namesBytes)
            dos.write(payloadOut.toByteArray())
        }
        return out.toByteArray()
    }
    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
