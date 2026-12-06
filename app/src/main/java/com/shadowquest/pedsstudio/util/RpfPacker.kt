package com.shadowquest.pedsstudio.util

import com.shadowquest.pedsstudio.model.Gender
import com.shadowquest.pedsstudio.model.PedEntry
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater

object RpfPacker {

    fun hasRsc7Header(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        return bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'S'.code.toByte() &&
            bytes[2] == 'C'.code.toByte() &&
            bytes[3] == '7'.code.toByte()
    }

    fun isValidModelName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > 63) return false
        return trimmed.matches(Regex("^[a-zA-Z][a-zA-Z0-9_]*$"))
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isValidDlcName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > 63) return false
        return trimmed.matches(Regex("^[a-zA-Z][a-zA-Z0-9_]*$"))
    }

    fun isValidResourceSize(sizeBytes: Long): Boolean {
        return sizeBytes >= 0L && sizeBytes < 0x00FFFFFFL
    }

    fun validateBatchForExport(dlcName: String, items: List<PedEntry>): String? {
        val cleanDlc = dlcName.trim()
        if (cleanDlc.isEmpty()) return "Nama DLC wajib diisi."
        if (items.isEmpty()) return "Tambahkan minimal 1 ped sebelum mengekspor DLC."
        for (ped in items) {
            if (ped.modelName.trim().isEmpty()) {
                return "Nama model ped tidak boleh kosong."
            }
            if (ped.files.isEmpty()) {
                return "Ped '${ped.modelName}' belum memiliki berkas aset."
            }
        }
        return null
    }

    private fun wrapRsc7IfNeeded(raw: ByteArray, version: Int = 1): ByteArray {
        if (hasRsc7Header(raw)) return raw
        val compressed = compressZlib(raw)
        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RSC7".toByteArray(StandardCharsets.US_ASCII))
        header.putInt(version)
        header.putInt(0)
        header.putInt(0)
        val out = ByteArrayOutputStream(header.capacity() + compressed.size)
        out.write(header.array())
        out.write(compressed)
        return out.toByteArray()
    }

    private fun compressZlib(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size.coerceAtLeast(64))
        val buf = ByteArray(8192)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            if (count <= 0) break
            out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun escapeXml(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    private fun padToBlock(bytes: ByteArray, blockSize: Int): ByteArray {
        if (blockSize <= 0) return bytes
        val target = if (bytes.size <= blockSize) blockSize else ((bytes.size + blockSize - 1) / blockSize) * blockSize
        if (target == bytes.size) return bytes
        return bytes.copyOf(target)
    }

    private fun buildComponentPedsRpf(
        items: List<PedEntry>,
        payloads: Map<String, ByteArray>
    ): ByteArray {
        val entries = mutableListOf<Pair<String, ByteArray>>()
        for (ped in items) {
            val baseModel = ped.modelName.trim().lowercase().ifBlank { "custom_ped" }
            for (f in ped.files) {
                val raw = payloads[f.id] ?: ByteArray(0)
                val ext = f.extension.trim().lowercase()
                val cleanName = f.displayName.trim().lowercase().ifBlank {
                    if (ext.isNotBlank()) "$baseModel.$ext" else baseModel
                }
                entries.add(cleanName to wrapRsc7IfNeeded(raw))
            }
        }
        if (entries.isEmpty()) {
            entries.add("placeholder.ymt" to compressZlib(ByteArray(0)))
        }

        val namesBuf = ByteArrayOutputStream()
        val nameOffsets = mutableListOf<Int>()
        for ((name, _) in entries) {
            nameOffsets.add(namesBuf.size())
            namesBuf.write(name.toByteArray(StandardCharsets.UTF_8))
            namesBuf.write(0)
        }
        while (namesBuf.size() % 16 != 0) namesBuf.write(0)
        val namesBytes = namesBuf.toByteArray()

        val headerSize = 16
        val entryTableSize = entries.size * 16
        var cursor = headerSize + entryTableSize + namesBytes.size
        while (cursor % 16 != 0) cursor++
        val padBefore = cursor - (headerSize + entryTableSize + namesBytes.size)

        val entriesBuf = ByteBuffer.allocate(entryTableSize).order(ByteOrder.LITTLE_ENDIAN)
        val payloadBuf = ByteArrayOutputStream()

        for (i in entries.indices) {
            val (_, comp) = entries[i]
            val alignedSize = ((comp.size + 15) / 16) * 16
            entriesBuf.putInt(nameOffsets[i])
            entriesBuf.putInt(alignedSize)
            entriesBuf.putInt(cursor)
            entriesBuf.putInt(0)

            payloadBuf.write(comp)
            val padLen = alignedSize - comp.size
            if (padLen > 0) payloadBuf.write(ByteArray(padLen))
            cursor += alignedSize
        }

        val headerBuf = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN)
        headerBuf.put("7FPR".toByteArray(StandardCharsets.US_ASCII))
        headerBuf.putInt(entries.size)
        headerBuf.putInt(namesBytes.size)
        headerBuf.putInt(1313165391)

        val out = ByteArrayOutputStream()
        out.write(headerBuf.array())
        out.write(entriesBuf.array())
        out.write(namesBytes)
        if (padBefore > 0) out.write(ByteArray(padBefore))
        out.write(payloadBuf.toByteArray())
        return padToBlock(out.toByteArray(), 3072)
    }

    private fun buildPedsMetaXml(items: List<PedEntry>): String {
        val sb = StringBuilder()
        sb.append("<CPedModelInfo__InitDataList>\n")
        sb.append(" <InitDatas>\n")
        for (ped in items) {
            val model = escapeXml(ped.modelName.trim().ifBlank { "custom_ped" })
            val isFemale = ped.gender == Gender.FEMALE
            val relGroup = if (isFemale) "CIVFEMALE" else "CIVMALE"
            val personality = if (isFemale) "Streamed_Female" else "Streamed_Male"
            sb.append("  <Item>\n")
            sb.append("   <Name>").append(model).append("</Name>\n")
            sb.append("   <PropsName>null</PropsName>\n")
            sb.append("   <Pedtype>PEDTYPE_PLAYER</Pedtype>\n")
            sb.append("   <CanSpawnInCar value=\"true\" />\n")
            sb.append("   <IsHeadBlendPed value=\"false\" />\n")
            sb.append("   <bOnlyBulkItemVariations value=\"false\" />\n")
            sb.append("   <RelationshipGroup>").append(relGroup).append("</RelationshipGroup>\n")
            sb.append("   <NavCapabilitiesName>STANDARD_PED</NavCapabilitiesName>\n")
            sb.append("   <PerceptionInfo>DEFAULT_PERCEPTION</PerceptionInfo>\n")
            sb.append("   <DefaultBrawlingStyle>BS_AI</DefaultBrawlingStyle>\n")
            sb.append("   <DefaultUnarmedWeapon>WEAPON_UNARMED</DefaultUnarmedWeapon>\n")
            sb.append("   <Personality>").append(personality).append("</Personality>\n")
            sb.append("   <CombatInfo>DEFAULT</CombatInfo>\n")
            sb.append("   <VfxInfoName>VFXPEDINFO_HUMAN_GENERIC</VfxInfoName>\n")
            sb.append("   <AmbientClipsForFlee>FLEE</AmbientClipsForFlee>\n")
            sb.append("   <Radio1>RADIO_GENRE_CLASSIC_ROCK</Radio1>\n")
            sb.append("   <Radio2>RADIO_GENRE_RIGHT_WING_TALK</Radio2>\n")
            sb.append("  </Item>\n")
        }
        sb.append(" </InitDatas>\n")
        sb.append("</CPedModelInfo__InitDataList>\n")
        return sb.toString()
    }
    private fun buildSetup2Xml(dlcTag: String): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<CDataFileMgr__ContentsOfDataFileXml><disabledFiles/><includedXmlFiles/><includedDataFiles><Item><filename>$dlcTag:/common/data/peds.meta</filename><fileType>PED_METADATA_FILE</fileType></Item></includedDataFiles><dataFiles><Item><filename>$dlcTag:/common/data/peds.meta</filename><fileType>PED_METADATA_FILE</fileType><overlay value=\"false\"/><disabled value=\"true\"/><persistent value=\"false\"/></Item><Item><filename>$dlcTag:/android/models/cdimages/componentpeds.rpf</filename><fileType>RPF_FILE</fileType><overlay value=\"true\"/><disabled value=\"true\"/><persistent value=\"true\"/></Item></dataFiles><contentChangeSets><Item><changeSetName>${dlcTag}_AUTOGEN</changeSetName><filesToDisable/><filesToEnable><Item>$dlcTag:/common/data/peds.meta</Item></filesToEnable></Item></contentChangeSets></CDataFileMgr__ContentsOfDataFileXml>"

    private fun buildContentXml(dlcTag: String): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<CDataFileMgr__ContentsOfDataFileXml><dataFiles><Item><filename>$dlcTag:/android/models/cdimages/componentpeds.rpf</filename><fileType>RPF_FILE</fileType><overlay value=\"true\"/><disabled value=\"true\"/><persistent value=\"true\"/></Item></dataFiles><contentChangeSets><Item><changeSetName>${dlcTag}_AUTOGEN</changeSetName><filesToDisable/><filesToEnable><Item>$dlcTag:/common/data/peds.meta</Item></filesToEnable></Item></contentChangeSets></CDataFileMgr__ContentsOfDataFileXml>"

    fun buildRpfContainer(
        dlcName: String,
        items: List<PedEntry>,
        payloads: Map<String, ByteArray> = emptyMap()
    ): ByteArray {
        val error = validateBatchForExport(dlcName, items)
        require(error == null) { error ?: "Validasi RPF gagal." }

        val cleanDlc = dlcName.trim().lowercase().replace(Regex("[^a-z0-9_]"), "_").ifBlank { "custom_dlc" }
        val dlcTag = if (cleanDlc.startsWith("dlc_")) cleanDlc else "dlc_$cleanDlc"

        val contentBytes = padToBlock(buildContentXml(dlcTag).toByteArray(StandardCharsets.UTF_8), 256)
        val setup2Bytes = padToBlock(buildSetup2Xml(dlcTag).toByteArray(StandardCharsets.UTF_8), 768)
        val pedsMetaBytes = padToBlock(buildPedsMetaXml(items).toByteArray(StandardCharsets.UTF_8), 1024)
        val compPedsBytes = buildComponentPedsRpf(items, payloads)

        val namesList = listOf(
            "",
            "android",
            "common",
            "content.xml",
            "setup2.xml",
            "models",
            "data",
            "cdimages",
            "peds.meta",
            "componentpeds.rpf"
        )

        val namesBuf = ByteArrayOutputStream()
        val nameOffsets = mutableListOf<Int>()
        for (n in namesList) {
            nameOffsets.add(namesBuf.size())
            namesBuf.write(n.toByteArray(StandardCharsets.UTF_8))
            namesBuf.write(0)
        }
        while (namesBuf.size() % 16 != 0) namesBuf.write(0)
        val namesBytes = namesBuf.toByteArray()

        val headerSize = 16
        val entryCount = namesList.size
        val entryTableSize = entryCount * 16
        var cursor = headerSize + entryTableSize + namesBytes.size
        while (cursor % 16 != 0) cursor++
        val padBeforeData = cursor - (headerSize + entryTableSize + namesBytes.size)

        val fileMap = mapOf(
            3 to contentBytes,
            4 to setup2Bytes,
            8 to pedsMetaBytes,
            9 to compPedsBytes
        )
        val fileOffsets = mutableMapOf<Int, Int>()
        val payloadBuf = ByteArrayOutputStream()

        for (idx in listOf(3, 4, 8, 9)) {
            val bytes = fileMap.getValue(idx)
            fileOffsets[idx] = cursor
            payloadBuf.write(bytes)
            cursor += bytes.size
            while (cursor % 16 != 0) {
                payloadBuf.write(0)
                cursor++
            }
        }

        val entriesBuf = ByteBuffer.allocate(entryTableSize).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until entryCount) {
            val nOff = nameOffsets[i]
            when (i) {
                0 -> {
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(0x80000000.toInt())
                    entriesBuf.putInt(1)
                    entriesBuf.putInt(2)
                }
                1 -> {
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(0x80000000.toInt())
                    entriesBuf.putInt(5)
                    entriesBuf.putInt(1)
                }
                2 -> {
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(0x80000000.toInt())
                    entriesBuf.putInt(6)
                    entriesBuf.putInt(1)
                }
                4 -> {
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(0x80000000.toInt())
                    entriesBuf.putInt(7)
                    entriesBuf.putInt(1)
                }
                5 -> {
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(0x80000000.toInt())
                    entriesBuf.putInt(8)
                    entriesBuf.putInt(1)
                }
                6 -> {
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(0x80000000.toInt())
                    entriesBuf.putInt(9)
                    entriesBuf.putInt(1)
                }
                7 -> {
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(0x80000000.toInt())
                    entriesBuf.putInt(10)
                    entriesBuf.putInt(1)
                }
                else -> {
                    val bytes = fileMap.getValue(i)
                    val off = fileOffsets.getValue(i)
                    entriesBuf.putInt(nOff)
                    entriesBuf.putInt(bytes.size)
                    entriesBuf.putInt(off)
                    entriesBuf.putInt(0)
                }
            }
        }

        val headerBuf = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN)
        headerBuf.put("7FPR".toByteArray(StandardCharsets.US_ASCII))
        headerBuf.putInt(entryCount)
        headerBuf.putInt(namesBytes.size)
        headerBuf.putInt(1313165391)

        val out = ByteArrayOutputStream()
        out.write(headerBuf.array())
        out.write(entriesBuf.array())
        out.write(namesBytes)
        if (padBeforeData > 0) out.write(ByteArray(padBeforeData))
        out.write(payloadBuf.toByteArray())
        return out.toByteArray()
    }
}
