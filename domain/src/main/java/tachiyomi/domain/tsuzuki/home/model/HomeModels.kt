package tachiyomi.domain.tsuzuki.home.model

import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.tsuzuki.collections.model.CollectionDisplayMode
import tachiyomi.domain.tsuzuki.collections.model.CollectionList
import tachiyomi.domain.tsuzuki.collections.model.CollectionTileFormat

data class HomeContinueReadingItem(
    val canonicalTitleId: String,
    val title: String,
    val canonicalChapterId: String,
    val chapterDisplayNumber: String,
    val lastPageRead: Long,
    val updatedAt: Long,
    val newChapterCount: Int = 0,
    val coverUrl: String? = null,
    val sourceCover: MangaCover? = null,
    val bannerUrl: String? = null,
) {
    init {
        require(newChapterCount >= 0) { "New chapter count must not be negative" }
    }
}

data class HomeFolderTile(
    val folderId: String,
    val title: String,
    val coverAssetId: String? = null,
    val tileFormat: CollectionTileFormat = CollectionTileFormat.WIDE,
    val hideTitle: Boolean = false,
)

data class HomeCollectionBrowse(
    val collectionId: String,
    val title: String,
    val folders: List<HomeFolderTile>,
    val displayMode: CollectionDisplayMode = CollectionDisplayMode.ROWS,
)

data class HomeFolderBrowse(
    val collectionId: String,
    val folderId: String,
    val title: String,
    val childFolders: List<HomeFolderTile>,
    val lists: List<CollectionList>,
    val displayMode: CollectionDisplayMode = CollectionDisplayMode.ROWS,
    val showAllTab: Boolean = true,
)

sealed interface HomeSection {
    data class CollectionSection(
        val collectionId: String,
        val title: String,
        val folders: List<HomeFolderTile>,
        val displayMode: CollectionDisplayMode = CollectionDisplayMode.ROWS,
        val landscapeMode: Boolean = false,
    ) : HomeSection
}
