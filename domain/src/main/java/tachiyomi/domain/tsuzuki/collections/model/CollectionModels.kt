package tachiyomi.domain.tsuzuki.collections.model

import tachiyomi.domain.tsuzuki.collections.query.QueryExpression

enum class CollectionOrigin {
    SYSTEM,
    USER,
}

enum class CollectionDisplayMode {
    ROWS,
    TABS,
}

data class TsuzukiCollection(
    val id: String,
    val title: String,
    val origin: CollectionOrigin,
    val sortOrder: Long,
    val schemaVersion: Int = CURRENT_COLLECTION_SCHEMA_VERSION,
    val revision: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val coverAssetId: String? = null,
    val pinnedOnHome: Boolean = false,
    val displayMode: CollectionDisplayMode = CollectionDisplayMode.ROWS,
    val showAllTab: Boolean = true,
    val landscapeMode: Boolean = false,
) {
    init {
        require(coverAssetId == null || isCollectionArtworkId(coverAssetId)) { "Invalid collection artwork ID" }
        require(id.isNotBlank()) { "Collection id cannot be blank" }
        require(title.isNotBlank()) { "Collection title cannot be blank" }
        require(sortOrder >= 0) { "Collection sortOrder cannot be negative" }
        require(schemaVersion > 0) { "Collection schemaVersion must be positive" }
        require(revision >= 0) { "Collection revision cannot be negative" }
    }
}

enum class CollectionTileFormat {
    WIDE,
    SQUARE,
    POSTER,
}

data class CollectionFolder(
    val id: String,
    val collectionId: String,
    val parentFolderId: String? = null,
    val title: String,
    val origin: CollectionOrigin,
    val sortOrder: Long,
    val schemaVersion: Int = CURRENT_COLLECTION_SCHEMA_VERSION,
    val revision: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val coverAssetId: String? = null,
    val tileFormat: CollectionTileFormat = CollectionTileFormat.WIDE,
    val hideTitle: Boolean = false,
) {
    init {
        require(coverAssetId == null || isCollectionArtworkId(coverAssetId)) { "Invalid collection artwork ID" }
        require(id.isNotBlank()) { "Folder id cannot be blank" }
        require(collectionId.isNotBlank()) { "Folder collectionId cannot be blank" }
        require(parentFolderId != id) { "Folder cannot be its own parent" }
        require(title.isNotBlank()) { "Folder title cannot be blank" }
        require(sortOrder >= 0) { "Folder sortOrder cannot be negative" }
        require(schemaVersion > 0) { "Folder schemaVersion must be positive" }
        require(revision >= 0) { "Folder revision cannot be negative" }
    }
}

data class CollectionList(
    val id: String,
    val collectionId: String,
    val folderId: String,
    val title: String,
    val providerId: String,
    val query: QueryExpression?,
    val sort: CollectionSortSelection,
    val layoutType: String? = null,
    val sortOrder: Long,
    val enabled: Boolean = true,
    val origin: CollectionOrigin,
    val schemaVersion: Int = CURRENT_COLLECTION_SCHEMA_VERSION,
    val revision: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
) {
    init {
        require(id.isNotBlank()) { "List id cannot be blank" }
        require(collectionId.isNotBlank()) { "List collectionId cannot be blank" }
        require(folderId.isNotBlank()) { "List folderId cannot be blank" }
        require(title.isNotBlank()) { "List title cannot be blank" }
        require(providerId.isNotBlank()) { "List providerId cannot be blank" }
        require(layoutType == null || layoutType.isNotBlank()) { "List layoutType cannot be blank" }
        require(sortOrder >= 0) { "List sortOrder cannot be negative" }
        require(schemaVersion > 0) { "List schemaVersion must be positive" }
        require(revision >= 0) { "List revision cannot be negative" }
    }
}

const val CURRENT_COLLECTION_SCHEMA_VERSION: Int = 2

/** SHA-256 of the image bytes; never a device URI, path, or expiring signed URL. */
private val collectionArtworkIdPattern = Regex("[a-f0-9]{64}")

fun isCollectionArtworkId(value: String): Boolean = collectionArtworkIdPattern.matches(value)
