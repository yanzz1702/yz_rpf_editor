package com.shadowquest.pedsstudio.model

enum class Gender(val label: String) {
    MALE("Pria"),
    FEMALE("Wanita")
}

data class PedAssetFile(
    val id: String,
    val displayName: String,
    val extension: String,
    val sizeBytes: Long,
    val relativePath: String,
    val isRsc7Verified: Boolean = false,
    val uriString: String = ""
)

data class PedEntry(
    val id: String,
    val pedKey: String,
    val modelName: String,
    val clipset: String,
    val gender: Gender,
    val streamed: Boolean,
    val hasModelFolder: Boolean,
    val files: List<PedAssetFile>,
    val isExpanded: Boolean = true
) {
    val extensionsSummary: List<String>
        get() = files.map { it.extension.uppercase() }.distinct().sorted()
}

data class StudioUiState(
    val dlcName: String = "squestpeds",
    val statusMessage: String = "",
    val isErrorStatus: Boolean = false,
    val items: List<PedEntry> = emptyList()
) {
    val totalFileCount: Int
        get() = items.sumOf { it.files.size }

    val totalSizeBytes: Long
        get() = items.sumOf { ped -> ped.files.sumOf { it.sizeBytes } }
}
