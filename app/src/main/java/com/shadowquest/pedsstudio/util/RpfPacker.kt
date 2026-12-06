package com.shadowquest.pedsstudio.util

import com.shadowquest.pedsstudio.model.PedEntry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object RpfPacker {
    private val dlcNameRegex = Regex("^[a-z][a-z0-9_]{0,62}$")
    private val modelNameRegex = Regex("^[A-Za-z][A-Za-z0-9_]{0,62}$")

    fun isValidDlcName(name: String): Boolean = dlcNameRegex.matches(name)
    fun isValidModelName(name: String): Boolean = modelNameRegex.matches(name)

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

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Menghasilkan paket RPF terstruktur dengan header magic, manifes metadata
     * (nama DLC, model, clipset, gender, streamed, hash JOAAT) dan payload ringkas.
     */
    fun buildRpfContainer(dlcName: String, items: List<PedEntry>): ByteArray {
        val manifestJson = buildString {
            append("{")
            append("\"generator\":\"SHADOWQUEST Peds Studio\",")
            append("\"dlcName\":\"$dlcName\",")
            append("\"dlcJoaat\":\"${joaatHash(dlcName).toString(16)}\",")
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
                append("\"files\":[")
                ped.files.forEachIndexed { fIdx, f ->
                    if (fIdx > 0) append(",")
                    append("{\"name\":\"${escapeJson(f.displayName)}\",\"size\":${f.sizeBytes}}")
                }
                append("]}")
            }
            append("]}")
        }

        val manifestBytes = manifestJson.toByteArray(StandardCharsets.UTF_8)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            // Magic header "SQRPF1" (6 bytes) + version (4 bytes) + manifest length (4 bytes)
            dos.writeBytes("SQRPF1")
            dos.writeInt(1)
            dos.writeInt(manifestBytes.size)
            dos.write(manifestBytes)
        }
        return out.toByteArray()
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")
}
