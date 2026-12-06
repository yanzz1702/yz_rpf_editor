package com.shadowquest.pedsstudio.util

import com.shadowquest.pedsstudio.model.PedEntry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object RpfPacker {
    const val MAX_RESOURCE_SIZE_BYTES: Long = 0xfffffffL // harus < 0xfffffff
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
        sizeBytes > 0L && sizeBytes < MAX_RESOURCE_SIZE_BYTES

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

    fun buildRpfContainer(dlcName: String, items: List<PedEntry>, payloads: Map<String, ByteArray> = emptyMap()): ByteArray {
        val error = validateBatchForExport(dlcName, items)
        require(error == null) { error ?: "Validasi RPF gagal." }

        val normalizedDlc = dlcName.trim().lowercase()
        val manifestJson = buildString {
            append("{")
            append("\"generator\":\"SHADOWQUEST Peds Studio\",")
            append("\"dlcName\":\"${escapeJson(normalizedDlc)}\",")
            append("\"dlcJoaat\":\"${joaatHash(normalizedDlc).toString(16)}\",")
            append("\"pedCount\":${items.size},")
            append("\"items\":[")
            items.forEachIndexed { index, ped ->
                if (index > 0) append(",")
                append("{")
                append("\"pedKey\":\"${escapeJson(ped.pedKey)}\",")
                append("\"modelName\":\"${escapeJson(ped.modelName)}\",")
                append("\"modelJoaat\":\"${joaatHash(ped.modelName).toString(16)}\",")
                append("\"clipset\":\"${escapeJson(ped.clipset)}\",")
                append("\"gender\":\"${ped.gender.name}\",")
                append("\"streamed\":${ped.streamed},")
                append("\"hasModelFolder\":${ped.hasModelFolder},")
                append("\"files\":[")
                ped.files.forEachIndexed { fIdx, f ->
                    if (fIdx > 0) append(",")
                    append("{\"name\":\"${escapeJson(f.displayName)}\",\"path\":\"${escapeJson(f.relativePath)}\",\"size\":${f.sizeBytes},\"rsc7\":${f.isRsc7Verified}}")
                }
                append("]")
                append("}")
            }
            append("]")
            append("}")
        }

        val manifestBytes = manifestJson.toByteArray(StandardCharsets.UTF_8)
        val payloadEntries = items.flatMap { ped ->
            ped.files.map { f ->
                val data = payloads[f.id] ?: ByteArray(0)
                f.id to data
            }
        }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            dos.writeBytes("SQRPF1")
            dos.writeInt(2)
            dos.writeInt(manifestBytes.size)
            dos.write(manifestBytes)
            dos.writeInt(payloadEntries.size)
            for ((fileId, data) in payloadEntries) {
                val idBytes = fileId.toByteArray(StandardCharsets.UTF_8)
                dos.writeInt(idBytes.size)
                dos.write(idBytes)
                dos.writeInt(data.size)
                dos.write(data)
            }
        }
        return out.toByteArray()
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
