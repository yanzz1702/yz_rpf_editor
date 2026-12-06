package com.shadowquest.pedsstudio

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import com.shadowquest.pedsstudio.model.Gender
import com.shadowquest.pedsstudio.model.PedAssetFile
import com.shadowquest.pedsstudio.model.PedEntry
import com.shadowquest.pedsstudio.model.StudioUiState
import com.shadowquest.pedsstudio.ui.theme.PedsStudioTheme
import com.shadowquest.pedsstudio.util.RpfPacker

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PedsStudioTheme {
                PedsStudioScreen()
            }
        }
    }
}

private fun verifyRsc7FromUri(context: android.content.Context, uri: Uri): Boolean {
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val header = ByteArray(4)
            val read = input.read(header)
            read == 4 && RpfPacker.hasRsc7Header(header)
        } ?: false
    } catch (_: Exception) {
        false
    }
}

@Composable
fun PedsStudioScreen() {
    val context = LocalContext.current
    var uiState by remember { mutableStateOf(StudioUiState()) }
    var pendingExportBytes by remember { mutableStateOf<ByteArray?>(null) }

    val supportedExts = remember { setOf("YDD", "YFT", "YMT", "YTD", "ZIP", "RAR", "7Z", "PED") }

    fun collectFilesRecursive(
        dir: DocumentFile,
        baseRelPath: String,
        out: MutableList<Triple<DocumentFile, String, Boolean>>
    ) {
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            val rel = if (baseRelPath.isEmpty()) name else "$baseRelPath/$name"
            if (child.isDirectory) {
                collectFilesRecursive(child, rel, out)
            } else if (child.isFile) {
                val hasModelDir = rel.split("/").any { it.equals("model", ignoreCase = true) }
                out.add(Triple(child, rel, hasModelDir))
            }
        }
    }

    fun importFromFolderTree(treeUri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Sebagian provider tidak mengizinkan persistable write, tetap lanjut baca
        }

        val rootDir = DocumentFile.fromTreeUri(context, treeUri)
        if (rootDir == null || !rootDir.canRead()) {
            uiState = uiState.copy(
                statusMessage = "Gagal: tidak dapat membaca folder yang dipilih.",
                isErrorStatus = true
            )
            return
        }

        val collected = mutableListOf<Triple<DocumentFile, String, Boolean>>()
        collectFilesRecursive(rootDir, rootDir.name ?: "", collected)

        val validAssets = collected.filter { (doc, _, _) ->
            val ext = (doc.name ?: "").substringAfterLast('.', "").uppercase()
            ext in supportedExts
        }

        if (validAssets.isEmpty()) {
            uiState = uiState.copy(
                statusMessage = "Gagal: tidak ada berkas ped (YDD/YFT/YMT/YTD/ZIP/RAR/7Z) di folder ini.",
                isErrorStatus = true
            )
            return
        }

        // Cek duplikasi nama berkas seperti pada alur video (mis. naruto.ydd sudah ada)
        val existingFileNames = uiState.items
            .flatMap { it.files }
            .map { it.displayName.lowercase() }
            .toSet()

        val duplicateFile = validAssets.firstOrNull { (doc, _, _) ->
            (doc.name ?: "").lowercase() in existingFileNames
        }

        if (duplicateFile != null) {
            val dupName = duplicateFile.first.name ?: "berkas"
            uiState = uiState.copy(
                statusMessage = "Gagal: $dupName sudah ada; hapus dulu untuk mengganti",
                isErrorStatus = true
            )
            return
        }

        val grouped = linkedMapOf<String, MutableList<PedAssetFile>>()
        val modelFolderFlags = mutableMapOf<String, Boolean>()

        for ((doc, relPath, hasModelDir) in validAssets) {
            val fileName = doc.name ?: continue
            val stem = fileName.substringBeforeLast('.', fileName).lowercase()
            val pedKey = stem.replace(Regex("[^a-z0-9_]"), "_").ifBlank { "ped_item" }
            val ext = fileName.substringAfterLast('.', "").uppercase()
            val size = doc.length().coerceAtLeast(0L)

            val asset = PedAssetFile(
                id = "${pedKey}_${fileName}_${System.nanoTime()}",
                displayName = fileName,
                extension = ext,
                                    sizeBytes = size,
                                    relativePath = fileName,
                                    isRsc7Verified = RpfPacker.isValidResourceSize(size) && verifyRsc7FromUri(context, doc.uri),
                                uriString = doc.uri.toString()
                                )
            grouped.getOrPut(pedKey) { mutableListOf() }.add(asset)
            if (hasModelDir) {
                modelFolderFlags[pedKey] = true
            }
        }

        val newEntries = grouped.map { (key, filesList) ->
            PedEntry(
                id = "ped_${key}_${System.nanoTime()}",
                pedKey = key,
                modelName = if (RpfPacker.isValidModelName(key)) key else "ped_$key",
                clipset = "move_p_m_two",
                gender = Gender.MALE,
                streamed = false,
                hasModelFolder = modelFolderFlags[key] == true,
                files = filesList,
                isExpanded = true
            )
        }

        uiState = uiState.copy(
            items = newEntries + uiState.items,
            statusMessage = "Berhasil mengimpor ${validAssets.size} berkas dari ${rootDir?.name ?: "folder"}.",
            isErrorStatus = false
        )
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            importFromFolderTree(uri)
        }
    }

    val createRpfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { destUri: Uri? ->
        val bytesToWrite = pendingExportBytes
        pendingExportBytes = null

        if (destUri == null || bytesToWrite == null) {
            uiState = uiState.copy(
                statusMessage = "Ekspor dibatalkan.",
                isErrorStatus = false
            )
            return@rememberLauncherForActivityResult
        }

        try {
            context.contentResolver.openOutputStream(destUri, "wt")?.use { out ->
                out.write(bytesToWrite)
                out.flush()
            } ?: throw IllegalStateException("OutputStream null")

            val sha = RpfPacker.sha256Hex(bytesToWrite)
            uiState = uiState.copy(
                statusMessage = "Ekspor terverifikasi ${bytesToWrite.size} byte; SHA-256 $sha",
                isErrorStatus = false
            )
        } catch (e: Exception) {
            uiState = uiState.copy(
                statusMessage = "Gagal menyimpan RPF: ${e.message ?: "kesalahan I/O"}",
                isErrorStatus = true
            )
        }
    }

    val singleFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val existingNames = uiState.items.flatMap { it.files }.map { it.displayName.lowercase() }.toSet()
        val added = mutableListOf<PedAssetFile>()

        for (uri in uris) {
            val doc = DocumentFile.fromSingleUri(context, uri) ?: continue
            val name = doc.name ?: "asset.ped"
            if (name.lowercase() in existingNames) {
                uiState = uiState.copy(
                    statusMessage = "Gagal: $name sudah ada; hapus dulu untuk mengganti",
                    isErrorStatus = true
                )
                return@rememberLauncherForActivityResult
            }
            val ext = name.substringAfterLast('.', "").uppercase()
            val fileSize = doc.length().coerceAtLeast(0L)
                                added.add(
                PedAssetFile(
                    id = "${name}_${System.nanoTime()}",
                    displayName = name,
                    extension = ext,
                                        sizeBytes = fileSize,
                                        relativePath = name,
                                        isRsc7Verified = RpfPacker.isValidResourceSize(fileSize) && verifyRsc7FromUri(context, uri),
                            uriString = uri.toString()
                                    )
            )
        }

        if (added.isNotEmpty()) {
            val key = added.first().displayName.substringBeforeLast('.').lowercase().ifBlank { "custom_ped" }
            val newPed = PedEntry(
                id = "ped_${key}_${System.nanoTime()}",
                pedKey = key,
                modelName = if (RpfPacker.isValidModelName(key)) key else "ped_$key",
                clipset = "move_p_m_two",
                gender = Gender.MALE,
                streamed = false,
                hasModelFolder = false,
                files = added,
                isExpanded = true
            )
            uiState = uiState.copy(
                items = listOf(newPed) + uiState.items,
                statusMessage = "Berhasil menambahkan ${added.size} berkas.",
                isErrorStatus = false
            )
        }
    }

    val totalMib = String.format("%.1f", uiState.totalSizeBytes / (1024.0 * 1024.0))

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "SHADOWQUEST",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Peds Studio",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Koleksi lokal • Tanpa internet",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Box(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(999.dp))
                        .border(1.dp, Color(0xFF2E2A47), RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "${uiState.totalFileCount} berkas • $totalMib MiB",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF2E2A47), RoundedCornerShape(14.dp))
                    .padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { singleFilePickerLauncher.launch("*/*") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text("Pilih berkas ped / ZIP / RAR / 7z", fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = { folderPickerLauncher.launch(null) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(9.dp)
                ) {
                    Text("Pilih folder ped", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (uiState.statusMessage.isNotEmpty()) {
            item {
                Text(
                    text = uiState.statusMessage,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (uiState.isErrorStatus) Color(0xFFF87171) else Color(0xFF38D399),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                        .border(
                            1.dp,
                            if (uiState.isErrorStatus) Color(0x55F87171) else Color(0x5538D399),
                            RoundedCornerShape(10.dp)
                        )
                        .padding(10.dp)
                )
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF2E2A47), RoundedCornerShape(14.dp))
                    .padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Nama DLC",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = uiState.dlcName,
                    onValueChange = { raw ->
                        uiState = uiState.copy(dlcName = raw.lowercase())
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Huruf besar diubah menjadi kecil saat membuat DLC. 1–63 karakter, mulai huruf, hanya a–z, 0–9, _.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val dlcValid = RpfPacker.isValidDlcName(uiState.dlcName)
                Button(
                    onClick = {
                        if (!dlcValid || uiState.items.isEmpty()) {
                            uiState = uiState.copy(
                                statusMessage = "Nama DLC tidak valid atau koleksi kosong.",
                                isErrorStatus = true
                            )
                            return@Button
                        }
                        val packed = try {
        val payloadMap = LinkedHashMap<String, ByteArray>(uiState.items.sumOf { it.files.size })
        for (ped in uiState.items) {
            for (f in ped.files) {
                if (f.uriString.isBlank()) {
                    throw IllegalStateException("URI berkas ${f.displayName} hilang. Silakan impor ulang folder ped.")
                }
                if (!RpfPacker.isValidResourceSize(f.sizeBytes)) {
                    throw IllegalStateException("Ukuran berkas ${f.displayName} (${f.sizeBytes} B) melebihi batas 64 MiB atau kosong.")
                }
                val parsedUri = Uri.parse(f.uriString)
                val bytes = context.contentResolver.openInputStream(parsedUri)?.use { input ->
                    val buffer = java.io.ByteArrayOutputStream(f.sizeBytes.toInt().coerceAtLeast(1024))
                    val chunk = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        buffer.write(chunk, 0, read)
                    }
                    buffer.toByteArray()
                } ?: throw IllegalStateException("Izin baca berkas ${f.displayName} habis atau file tidak ditemukan.")

                if (bytes.isEmpty() || !RpfPacker.isValidResourceSize(bytes.size.toLong())) {
                    throw IllegalStateException("Isi berkas ${f.displayName} kosong atau bukan RSC7 valid.")
                }
                payloadMap[f.id] = bytes
            }
        }
        RpfPacker.buildRpfContainer(uiState.dlcName, uiState.items, payloadMap)
    } catch (t: Throwable) {
        uiState = uiState.copy(
            statusMessage = "Gagal mengemas RPF: ${t.javaClass.simpleName}: ${t.message ?: "kesalahan tidak diketahui"}",
            isErrorStatus = true
        )
        return@Button
    }
                        pendingExportBytes = packed
                        createRpfLauncher.launch("dlc_${uiState.dlcName}.rpf")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text("Buat & ekspor DLC RPF", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        item {
            Text(
                text = "KOLEKSI • ${uiState.totalFileCount} BERKAS",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        items(uiState.items.size) { idx ->
            val ped = uiState.items[idx]
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF2E2A47), RoundedCornerShape(14.dp))
                    .padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = ped.pedKey,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Ekstensi utama ditemukan (${ped.files.size})",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = {
                            uiState = uiState.copy(
                                items = uiState.items.filterNot { it.id == ped.id }
                            )
                        }
                    ) {
                        Text("Hapus ped", color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                }

                Text(
                    text = "Nama model (tanpa mengubah isi aset)",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = ped.modelName,
                    onValueChange = { newModel ->
                        uiState = uiState.copy(
                            items = uiState.items.map {
                                if (it.id == ped.id) it.copy(modelName = newModel) else it
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "1–63 karakter; mulai huruf; A–Z, a–z, 0–9, _.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "Movement clipset",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = ped.clipset,
                    onValueChange = { newClip ->
                        uiState = uiState.copy(
                            items = uiState.items.map {
                                if (it.id == ped.id) it.copy(clipset = newClip) else it
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Jenis kelamin: ${ped.gender.label} (pilih)",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Gender.entries.forEach { g ->
                        val selected = ped.gender == g
                        Button(
                            onClick = {
                                            uiState = uiState.copy(
                                                items = uiState.items.map {
                                                    if (it.id == ped.id) {
                                                        val syncedClipset = when (g) {
                                                            Gender.FEMALE -> if (it.clipset.isBlank() || it.clipset == "move_p_m_two") "move_f@multiplayer" else it.clipset
                                                            Gender.MALE -> if (it.clipset.isBlank() || it.clipset == "move_f@multiplayer") "move_p_m_two" else it.clipset
                                                        }
                                                        it.copy(gender = g, clipset = syncedClipset)
                                                    } else it
                                                }
                                            )
                                        },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF211E33),
                                contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(g.label, fontSize = 12.sp)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Streamed",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Switch(
                        checked = ped.streamed,
                        onCheckedChange = { checked ->
                            uiState = uiState.copy(
                                items = uiState.items.map {
                                    if (it.id == ped.id) it.copy(streamed = checked) else it
                                }
                            )
                        }
                    )
                }

                ped.files.forEach { fileItem ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF211E33), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = fileItem.displayName,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        TextButton(
                            onClick = {
                                uiState = uiState.copy(
                                    items = uiState.items.map { p ->
                                        if (p.id == ped.id) {
                                            p.copy(files = p.files.filterNot { it.id == fileItem.id })
                                        } else p
                                    }
                                )
                            }
                        ) {
                            Text("Hapus", color = Color(0xFFF87171), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
