package com.shadowquest.pedsstudio.util

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object ReferenceTools {
    const val RPF7_MAGIC = "7FPR"
    const val RPF7_VERSION_TAG = 1313165391
    const val RSC7_MAGIC = "RSC7"
    const val FOLDER_FLAG_MASK = 0x80000000.toInt()
    const val MAX_RESOURCE_SIZE = 0x00FFFFFFL
    const val MAX_COLLECTION_BYTES = 512L * 1024L * 1024L

    fun align16(value: Int): Int = ((value + 15) / 16) * 16

    fun isRsc7(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        return bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'S'.code.toByte() &&
            bytes[2] == 'C'.code.toByte() &&
            bytes[3] == '7'.code.toByte()
    }

    fun buildRsc7Header(version: Int = 1, systemFlags: Int = 0, graphicsFlags: Int = 0): ByteArray {
        val buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(RSC7_MAGIC.toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(version)
        buf.putInt(systemFlags)
        buf.putInt(graphicsFlags)
        return buf.array()
    }

    fun sha256(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    fun verifyRpfRootStructure(rpfBytes: ByteArray): Pair<Boolean, String> {
        if (rpfBytes.size < 16) return false to "RPF terlalu kecil"
        val magic = String(rpfBytes, 0, 4, StandardCharsets.US_ASCII)
        if (magic != RPF7_MAGIC) return false to "Magic RPF tidak valid: $magic"
        val buf = ByteBuffer.wrap(rpfBytes).order(ByteOrder.LITTLE_ENDIAN)
        val entryCount = buf.getInt(4)
        val namesSize = buf.getInt(8)
        if (entryCount < 1 || namesSize <= 0) return false to "Tabel entri/nama kosong"
        val tableEnd = 16 + entryCount * 16 + namesSize
        if (tableEnd > rpfBytes.size) return false to "Tabel RPF melebihi ukuran berkas"
        val rootFlags = buf.getInt(16 + 4)
        val rootIsFolder = (rootFlags and FOLDER_FLAG_MASK) != 0
        if (!rootIsFolder) return false to "RPF root is not a folder"
        return true to "OK"
    }
}
