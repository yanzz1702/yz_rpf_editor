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
    val relativePath: String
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
    val items: List<PedEntry> = listOf(
        PedEntry(
            id = "default_naruto",
            pedKey = "naruto",
            modelName = "naruto",
            clipset = "move_p_m_two",
            gender = Gender.MALE,
            streamed = false,
            hasModelFolder = false,
            files = listOf(
                PedAssetFile("f1", "naruto.ydd", "YDD", 468_000L, "naruto/naruto.ydd"),
                PedAssetFile("f2", "naruto.yft", "YFT", 16_068_000L, "naruto/naruto.yft"),
                PedAssetFile("f3", "naruto.ymt", "YMT", 849_000L, "naruto/naruto.ymt"),
                PedAssetFile("f4", "naruto.ytd", "YTD", 234_500L, "naruto/naruto.ytd")
            ),
            isExpanded = true
        )
    )
) {
    val totalFileCount: Int
        get() = items.sumOf { it.files.size }

    val totalSizeBytes: Long
        get() = items.sumOf { ped -> ped.files.sumOf { it.sizeBytes } }
}
