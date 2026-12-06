package com.shadowquest.pedsstudio

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject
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

    fun buildStateJson(): String {
        val root = JSONObject()
        root.put("dlcName", uiState.dlcName)
        root.put("statusMessage", uiState.statusMessage)
        root.put("isErrorStatus", uiState.isErrorStatus)
        root.put("totalFileCount", uiState.totalFileCount)
        root.put("totalSizeBytes", uiState.totalSizeBytes)
        val arr = JSONArray()
        uiState.items.forEach { ped ->
            val obj = JSONObject()
            obj.put("id", ped.id)
            obj.put("pedKey", ped.pedKey)
            obj.put("modelName", ped.modelName)
            obj.put("clipset", ped.clipset)
            obj.put("gender", ped.gender.name)
            obj.put("streamed", ped.streamed)
            obj.put("extensionsSummary", JSONArray(ped.extensionsSummary))
            val filesArr = JSONArray()
            ped.files.forEach { f ->
                val fObj = JSONObject()
                fObj.put("id", f.id)
                fObj.put("displayName", f.displayName)
                fObj.put("extension", f.extension)
                fObj.put("sizeBytes", f.sizeBytes)
                filesArr.put(fObj)
            }
            obj.put("files", filesArr)
            arr.put(obj)
        }
        root.put("items", arr)
        return JSONObject.quote(root.toString())
    }

    var webViewRef: WebView? = null
    fun pushStateToWeb() {
        val jsonLit = buildStateJson()
        context.mainExecutor.execute {
            webViewRef?.evaluateJavascript("if(window.renderAppState){window.renderAppState(JSON.parse($jsonLit));}", null)
        }
    }

    androidx.compose.runtime.LaunchedEffect(uiState) {
        pushStateToWeb()
    }

    val bridge = object {
        @JavascriptInterface fun pickFiles() { context.mainExecutor.execute { singleFilePickerLauncher.launch(arrayOf("*/*")) } }
        @JavascriptInterface fun pickFolder() { context.mainExecutor.execute { folderPickerLauncher.launch(null) } }
        @JavascriptInterface fun setDlcName(name: String) {
            context.mainExecutor.execute { uiState = uiState.copy(dlcName = name.lowercase().replace(Regex("[^a-z0-9_]"), "")) }
        }
        @JavascriptInterface fun updatePed(pedId: String, field: String, value: String) {
            context.mainExecutor.execute {
                uiState = uiState.copy(items = uiState.items.map { p ->
                    if (p.id != pedId) p else when (field) {
                        "modelName" -> p.copy(modelName = value)
                        "clipset" -> p.copy(clipset = value)
                        "gender" -> p.copy(gender = if (value == "FEMALE") com.shadowquest.pedsstudio.model.Gender.FEMALE else com.shadowquest.pedsstudio.model.Gender.MALE)
                        "streamed" -> p.copy(streamed = value.toBooleanStrictOrNull() ?: p.streamed)
                        else -> p
                    }
                })
            }
        }
        @JavascriptInterface fun removePed(pedId: String) {
            context.mainExecutor.execute { uiState = uiState.copy(items = uiState.items.filterNot { it.id == pedId }) }
        }
        @JavascriptInterface fun removeFile(pedId: String, fileId: String) {
            context.mainExecutor.execute {
                uiState = uiState.copy(items = uiState.items.map { p ->
                    if (p.id == pedId) p.copy(files = p.files.filterNot { it.id == fileId }) else p
                })
            }
        }
        @JavascriptInterface fun exportDlc(dlcName: String) {
            context.mainExecutor.execute {
                val clean = dlcName.trim().lowercase().ifEmpty { uiState.dlcName.ifEmpty { "squestpeds" } }
                val err = com.shadowquest.pedsstudio.util.RpfPacker.validateBatchForExport(clean, uiState.items)
                if (err != null) {
                    uiState = uiState.copy(dlcName = clean, statusMessage = err, isErrorStatus = true)
                } else {
                    uiState = uiState.copy(dlcName = clean, statusMessage = "Menyiapkan ekspor $clean.rpf...", isErrorStatus = false)
                    createRpfLauncher.launch("$clean.rpf")
                }
            }
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                addJavascriptInterface(bridge, "AndroidBridge")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        pushStateToWeb()
                    }
                }
                loadUrl("file:///android_asset/peds_studio_ui.html")
                webViewRef = this
            }
        }
    )
}
