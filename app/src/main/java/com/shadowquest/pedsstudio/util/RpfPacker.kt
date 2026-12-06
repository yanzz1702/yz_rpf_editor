package com.shadowquest.pedsstudio.util

import com.shadowquest.pedsstudio.model.PedEntry
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
            if (f.sizeBytes < 16L) {
                return "Ditolak: '${f.displayName}' terlalu kecil untuk berkas resource GTA V."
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
        val metaString = buildString {
            append("{\"dlc\":\"")
            append(escapeJson(normalizedDlc))
            append("\",\"peds\":[")
            items.forEachIndexed { idx, ped ->
                if (idx > 0) append(",")
                append("{\"modelName\":\"")
                append(escapeJson(ped.modelName))
                append("\",\"clipset\":\"")
                append(escapeJson(ped.clipset))
                append("\",\"gender\":\"")
                append(escapeJson(ped.gender.name.lowercase()))
                append("\",\"files\":[")
                ped.files.forEachIndexed { fIdx, f ->
                    if (fIdx > 0) append(",")
                    append("\"")
                    append(escapeJson(f.displayName.lowercase()))
                    append("\"")
                }
                append("]}")
            }
            append("]}")
        }
        val metaJson = metaString.toByteArray(StandardCharsets.UTF_8)

        val rawEntries = mutableListOf<Triple<String, Int, ByteArray>>()
        for (ped in items) {
            for (f in ped.files) {
                val data = payloads[f.id] ?: ByteArray(0)
                val cleanName = f.displayName.trim().lowercase().ifBlank { "${ped.modelName}.${f.extension.lowercase()}" }
                rawEntries.add(Triple(cleanName, data.size, data))
            }
        }
        rawEntries.add(Triple("peds.meta", metaJson.size, metaJson))

        val namesBuf = ByteArrayOutputStream()
        val nameOffsets = mutableListOf<Int>()
        for ((entryName, _, _) in rawEntries) {
            nameOffsets.add(namesBuf.size())
            namesBuf.write(entryName.toByteArray(StandardCharsets.UTF_8))
            namesBuf.write(0)
        }
        while (namesBuf.size() % 16 != 0) {
            namesBuf.write(0)
        }
        val namesBytes = namesBuf.toByteArray()

        val headerSize = 16
        val entryTableSize = rawEntries.size * 16
        var dataCursor = headerSize + entryTableSize + namesBytes.size
        while (dataCursor % 16 != 0) {
            dataCursor++
        }
        val padBeforeData = dataCursor - (headerSize + entryTableSize + namesBytes.size)

        val payloadBuf = ByteArrayOutputStream()
        val entriesBuf = ByteBuffer.allocate(entryTableSize).order(ByteOrder.LITTLE_ENDIAN)

        for (i in rawEntries.indices) {
            val (entryName, sz, data) = rawEntries[i]
            val nameOff = nameOffsets[i]
            val hashInt = joaatHash(entryName).toInt()
            val dataOff = if (sz > 0) dataCursor else 0
            entriesBuf.putInt(nameOff)
            entriesBuf.putInt(sz)
            entriesBuf.putInt(dataOff)
            entriesBuf.putInt(hashInt)
            if (sz > 0) {
                payloadBuf.write(data)
                dataCursor += sz
                while (dataCursor % 16 != 0) {
                    payloadBuf.write(0)
                    dataCursor++
                }
            }
        }

        val headerBuf = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN)
        headerBuf.put("RPF7".toByteArray(StandardCharsets.US_ASCII))
        headerBuf.putInt(rawEntries.size)
        headerBuf.putInt(namesBytes.size)
        headerBuf.putInt(0)

        val out = ByteArrayOutputStream()
        out.write(headerBuf.array())
        out.write(entriesBuf.array())
        out.write(namesBytes)
        if (padBeforeData > 0) {
            out.write(ByteArray(padBeforeData))
        }
        out.write(payloadBuf.toByteArray())
        return out.toByteArray()
    }
    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
