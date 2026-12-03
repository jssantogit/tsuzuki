package tachiyomi.domain.tsuzuki.home

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.collections.model.CollectionDisplayMode
import tachiyomi.domain.tsuzuki.collections.model.CollectionFolder
import tachiyomi.domain.tsuzuki.collections.model.CollectionList
import tachiyomi.domain.tsuzuki.collections.model.CollectionOrigin
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortSelection
import tachiyomi.domain.tsuzuki.collections.model.CollectionTileFormat
import tachiyomi.domain.tsuzuki.collections.model.TsuzukiCollection
import tachiyomi.domain.tsuzuki.collections.repository.CollectionStore
import tachiyomi.domain.tsuzuki.home.interactor.GetConfiguredHomeSections
import tachiyomi.domain.tsuzuki.home.model.HomeFolderTile
import tachiyomi.domain.tsuzuki.home.model.HomeSection

class GetConfiguredHomeSectionsTest {

    @Test
    fun `home has no discovery rows when user has no collections`() = runTest {
        val store = FakeCollectionStore()
        val interactor = GetConfiguredHomeSections(store)

        interactor.execute() shouldBe emptyList()
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `system collection does not become default Home discovery`() = runTest {
        val store = FakeCollectionStore().apply {
            addGraph(origin = CollectionOrigin.SYSTEM)
        }
        val interactor = GetConfiguredHomeSections(store)

        interactor.execute() shouldBe emptyList()
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `user collection exposes root folder tiles without executing lists on Home`() = runTest {
        val store = FakeCollectionStore().apply {
            addGraph(origin = CollectionOrigin.USER)
            lists["folder-1"] = listOf(
                list(id = "enabled", enabled = true, sortOrder = 0),
            )
        }
        val interactor = GetConfiguredHomeSections(store)

        interactor.execute() shouldBe listOf(
            HomeSection.CollectionSection(
                collectionId = "collection-1",
                title = "My Home",
                folders = listOf(
                    HomeFolderTile(
                        folderId = "folder-1",
                        title = "Rows",
                    ),
                ),
            ),
        )
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `Home projects cover references without requesting any catalog lists`() = runTest {
        val store = FakeCollectionStore().apply { addGraph(CollectionOrigin.USER) }
        val collectionAsset = "a".repeat(64)
        val folderAsset = "b".repeat(64)
        store.upsertCollection(requireNotNull(store.getCollection("collection-1")).copy(coverAssetId = collectionAsset))
        store.upsertFolder(
            requireNotNull(store.getFolder("folder-1")).copy(
                coverAssetId = folderAsset,
                tileFormat = CollectionTileFormat.POSTER,
                hideTitle = true,
            ),
        )
        val interactor = GetConfiguredHomeSections(store)
        val expected = HomeSection.CollectionSection(
            collectionId = "collection-1",
            title = "My Home",
            folders = listOf(
                HomeFolderTile("folder-1", "Rows", folderAsset, CollectionTileFormat.POSTER, hideTitle = true),
            ),
            coverAssetId = collectionAsset,
        )
        interactor.execute() shouldBe listOf(expected)
        interactor.subscribe().first() shouldBe listOf(expected)
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `pinned collections precede regular collections while preserving order within each group`() = runTest {
        val store = FakeCollectionStore().apply { addGraph(CollectionOrigin.USER) }
        val original = requireNotNull(store.getCollection("collection-1"))
        store.upsertCollection(original.copy(id = "regular-2", sortOrder = 1))
        store.upsertCollection(original.copy(id = "pinned-2", sortOrder = 3, pinnedOnHome = true))
        store.upsertCollection(original.copy(id = "pinned-1", sortOrder = 2, pinnedOnHome = true))
        val interactor = GetConfiguredHomeSections(store)
        val expected = listOf("pinned-1", "pinned-2", "collection-1", "regular-2")
        interactor.execute().filterIsInstance<HomeSection.CollectionSection>().map { it.collectionId } shouldBe expected
        interactor.subscribe().first().filterIsInstance<HomeSection.CollectionSection>()
            .map { it.collectionId } shouldBe expected
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `collection display mode is projected without executing provider lists`() = runTest {
        val store = FakeCollectionStore().apply { addGraph(CollectionOrigin.USER) }
        val original = requireNotNull(store.getCollection("collection-1"))
        store.upsertCollection(original.copy(displayMode = CollectionDisplayMode.TABS, showAllTab = true))
        val interactor = GetConfiguredHomeSections(store)
        interactor.execute().filterIsInstance<HomeSection.CollectionSection>()
            .single().displayMode shouldBe CollectionDisplayMode.TABS
        interactor.subscribeCollection(original.id).first()?.displayMode shouldBe CollectionDisplayMode.TABS
        interactor.subscribeCollection(original.id).first()?.showAllTab shouldBe true
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `collection browse exposes root folders as stable navigation tiles`() = runTest {
        val store = FakeCollectionStore().apply {
            addGraph(origin = CollectionOrigin.USER)
            addRootFolder(
                id = "folder-2",
                title = "Second",
                sortOrder = 1,
                listsForFolder = listOf(
                    list(
                        id = "second-list",
                        enabled = true,
                        sortOrder = 0,
                        folderId = "folder-2",
                    ),
                ),
            )
        }
        val interactor = GetConfiguredHomeSections(store)

        val browse = interactor.subscribeCollection("collection-1").first()

        browse?.collectionId shouldBe "collection-1"
        browse?.title shouldBe "My Home"
        browse?.folders shouldBe listOf(
            HomeFolderTile(
                folderId = "folder-1",
                title = "Rows",
            ),
            HomeFolderTile(
                folderId = "folder-2",
                title = "Second",
            ),
        )
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `collection navigation excludes nested folders and does not load lists`() = runTest {
        val store = FakeCollectionStore().apply { addGraph(CollectionOrigin.USER) }
        store.upsertFolder(
            requireNotNull(store.getFolder("folder-1")).copy(
                id = "nested-folder",
                title = "Nested",
                parentFolderId = "folder-1",
            ),
        )
        val interactor = GetConfiguredHomeSections(store)

        interactor.subscribeCollection("collection-1").first()?.folders?.map { it.folderId } shouldBe
            listOf("folder-1")
        store.getListsCalls shouldBe 0
        interactor.subscribeFolder("collection-1", "folder-1").first()?.childFolders?.map { it.folderId } shouldBe
            listOf("nested-folder")
    }

    @Test
    fun `row projection preserves root order and only enabled list definitions`() = runTest {
        val store = FakeCollectionStore().apply {
            addGraph(CollectionOrigin.USER)
            lists["folder-1"] = listOf(
                list("later", true, 2),
                list("disabled", false, 0),
                list("first", true, 1),
                list("deleted", true, 0).copy(deletedAt = 2),
            )
            addRootFolder("folder-2", "Second", 1, listOf(list("other", true, 0, "folder-2")))
        }
        store.upsertFolder(
            requireNotNull(store.getFolder("folder-1")).copy(
                id = "nested",
                parentFolderId = "folder-1",
            ),
        )
        val rows = GetConfiguredHomeSections(store).subscribeCollectionRows("collection-1").first()
        rows.map { it.folderId } shouldBe listOf("folder-1", "folder-2")
        rows.map { row -> row.lists.map { it.id } } shouldBe listOf(listOf("first", "later"), listOf("other"))
        rows.first().childFolders.map { it.folderId } shouldBe listOf("nested")
        store.getListsCalls shouldBe 0
    }

    @Test
    fun `rows do not expose system or missing collection definitions`() = runTest {
        val store = FakeCollectionStore().apply { addGraph(CollectionOrigin.SYSTEM) }
        val interactor = GetConfiguredHomeSections(store)
        interactor.subscribeCollectionRows("collection-1").first() shouldBe emptyList()
        interactor.subscribeCollectionRows("missing").first() shouldBe emptyList()
    }

    private class FakeCollectionStore : CollectionStore {
        private val collections = mutableListOf<TsuzukiCollection>()
        private val collectionFlow = MutableStateFlow<List<TsuzukiCollection>>(emptyList())
        private val folders = mutableMapOf<String, List<CollectionFolder>>()
        val lists = mutableMapOf<String, List<CollectionList>>()
        var getListsCalls = 0

        fun addRootFolder(
            id: String,
            title: String,
            sortOrder: Long,
            listsForFolder: List<CollectionList>,
        ) {
            val collection = collections.single()
            val folder = CollectionFolder(
                id = id,
                collectionId = collection.id,
                title = title,
                origin = collection.origin,
                sortOrder = sortOrder,
                createdAt = 1,
                updatedAt = 1,
            )
            folders[collection.id] = folders[collection.id].orEmpty() + folder
            lists[id] = listsForFolder
        }

        fun addGraph(origin: CollectionOrigin) {
            val collection = TsuzukiCollection(
                id = "collection-1",
                title = "My Home",
                origin = origin,
                sortOrder = 0,
                createdAt = 1,
                updatedAt = 1,
            )
            val folder = CollectionFolder(
                id = "folder-1",
                collectionId = collection.id,
                title = "Rows",
                origin = origin,
                sortOrder = 0,
                createdAt = 1,
                updatedAt = 1,
            )
            collections += collection
            collectionFlow.value = collections.toList()
            folders[collection.id] = listOf(folder)
            lists[folder.id] = listOf(list("list-1", true, 0))
        }

        override suspend fun getCollection(id: String) =
            collections.firstOrNull { it.id == id }

        override suspend fun getCollections(includeDeleted: Boolean) =
            collections.filter { includeDeleted || it.deletedAt == null }

        override fun observeCollections(): Flow<List<TsuzukiCollection>> = collectionFlow

        override suspend fun upsertCollection(collection: TsuzukiCollection) {
            collections.removeAll { it.id == collection.id }
            collections += collection
            collectionFlow.value = collections.toList()
        }

        override suspend fun getFolder(id: String) =
            folders.values.flatten().firstOrNull { it.id == id }

        override suspend fun getFolders(collectionId: String, includeDeleted: Boolean) =
            folders[collectionId].orEmpty().filter { includeDeleted || it.deletedAt == null }

        override fun observeFolders(collectionId: String): Flow<List<CollectionFolder>> =
            MutableStateFlow(folders[collectionId].orEmpty())

        override suspend fun upsertFolder(folder: CollectionFolder) {
            folders[folder.collectionId] =
                folders[folder.collectionId].orEmpty().filterNot { it.id == folder.id } + folder
        }

        override suspend fun getList(id: String) =
            lists.values.flatten().firstOrNull { it.id == id }

        override suspend fun getLists(folderId: String, includeDeleted: Boolean): List<CollectionList> {
            getListsCalls += 1
            return lists[folderId].orEmpty().filter { includeDeleted || it.deletedAt == null }
        }

        override fun observeLists(folderId: String): Flow<List<CollectionList>> =
            MutableStateFlow(lists[folderId].orEmpty())

        override suspend fun upsertList(list: CollectionList) {
            lists[list.folderId] =
                lists[list.folderId].orEmpty().filterNot { it.id == list.id } + list
        }
    }
}

private fun list(
    id: String,
    enabled: Boolean,
    sortOrder: Long,
    folderId: String = "folder-1",
) = CollectionList(
    id = id,
    collectionId = "collection-1",
    folderId = folderId,
    title = id,
    providerId = "kitsu",
    query = null,
    sort = CollectionSortSelection.DEFAULT,
    sortOrder = sortOrder,
    enabled = enabled,
    origin = CollectionOrigin.USER,
    createdAt = 1,
    updatedAt = 1,
)
