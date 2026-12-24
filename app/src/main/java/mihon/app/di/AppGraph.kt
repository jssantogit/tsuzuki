package mihon.app.di

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metrox.viewmodel.MetroViewModelFactory
import dev.zacsweers.metrox.viewmodel.ViewModelGraph
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.service.DelayedTrackingUpdateJob
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.MetadataUpdateJob
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.DiagnosticCaptureSession
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.MangaAllSmokeRunner
import eu.kanade.tachiyomi.data.tsuzuki.integration.BuiltinIntegrationProviderRegistry
import eu.kanade.tachiyomi.data.tsuzuki.supabase.DefaultSupabaseAccountRepository
import eu.kanade.tachiyomi.data.tsuzuki.supabase.SupabaseSyncJob
import eu.kanade.tachiyomi.data.tsuzuki.supabase.SupabaseSyncRuntime
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.util.ExtensionInstallActivity
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.provider.repository.InstalledScriptProviderRegistry
import eu.kanade.tachiyomi.provider.runtime.ProviderManagedFileStore
import eu.kanade.tachiyomi.provider.runtime.ProviderP2pJobManager
import eu.kanade.tachiyomi.provider.torrent.ProviderTorrentPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegateImpl
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.setting.track.BaseOAuthLoginActivity
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.CrashLogUtil
import kotlinx.serialization.json.Json
import mihon.core.metro.IsDebugBuild
import mihon.domain.extension.interactor.GetExtensionStoreCountAsFlow
import tachiyomi.core.provider.supplychain.ProviderRepositoryManager
import tachiyomi.data.Database
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.ResetCategoryFlags
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.ResetViewerFlags
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.tsuzuki.account.repository.AccountRepository
import tachiyomi.domain.tsuzuki.addon.repository.AddonRepository
import tachiyomi.domain.tsuzuki.addon.repository.AddonSyncIntentRepository
import tachiyomi.domain.tsuzuki.catalog.interactor.ResolveClearLogo
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.library.interactor.RefreshUserLibraries
import tachiyomi.domain.tsuzuki.provider.ProviderRegistry
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingGateway
import tachiyomi.domain.tsuzuki.provider.reading.ResolveProviderChapterReading
import tachiyomi.domain.tsuzuki.provider.torrent.PrepareProviderChapterTorrent
import tachiyomi.domain.tsuzuki.reader.model.CanonicalReaderPreferences
import tachiyomi.domain.tsuzuki.source.service.ReadingSourceGateway

@DependencyGraph(
    scope = AppScope::class,
    bindingContainers = [AppBindings::class],
)
interface AppGraph : ViewModelGraph {
    fun inject(app: App)
    fun inject(mainActivity: MainActivity)
    fun inject(readerActivity: ReaderActivity)
    fun inject(webViewActivity: WebViewActivity)
    fun inject(baseOAuthLoginActivity: BaseOAuthLoginActivity)
    fun inject(libraryUpdateJob: LibraryUpdateJob)
    fun inject(supabaseSyncJob: SupabaseSyncJob)
    fun inject(metadataUpdateJob: MetadataUpdateJob)
    fun inject(backupRestoreJob: BackupRestoreJob)
    fun inject(backupCreateJob: BackupCreateJob)
    fun inject(delayedTrackingUpdateJob: DelayedTrackingUpdateJob)
    fun inject(downloadJob: DownloadJob)
    fun inject(notificationReceiver: NotificationReceiver)
    fun inject(notificationReceiver: SecureActivityDelegateImpl)
    fun inject(extensionInstallActivity: ExtensionInstallActivity)

    val context: Context

    // AppScope singletons also used by isolated Android Reader instrumentation.
    val database: Database
    val sqlDriver: SqlDriver

    val viewModelFactory: MetroViewModelFactory

    val basePreferences: BasePreferences
    val uiPreferences: UiPreferences
    val readerPreferences: ReaderPreferences
    val networkPreferences: NetworkPreferences
    val libraryPreferences: LibraryPreferences
    val sourcePreferences: SourcePreferences
    val trackPreferences: TrackPreferences
    val backupPreferences: BackupPreferences
    val storagePreferences: StoragePreferences
    val privacyPreferences: PrivacyPreferences
    val securityPreferences: SecurityPreferences
    val downloadPreferences: DownloadPreferences
    val canonicalReaderPreferences: CanonicalReaderPreferences

    val crashLogUtil: CrashLogUtil
    val structuredDiagnosticRecorder: StructuredDiagnosticRecorder
    val resolveClearLogo: ResolveClearLogo
    val diagnosticCaptureSession: DiagnosticCaptureSession
    val mangaAllSmokeRunner: MangaAllSmokeRunner

    val downloadManager: DownloadManager

    val trustExtension: TrustExtension

    val sourceManager: SourceManager
    val providerRepositoryManager: ProviderRepositoryManager
    val providerRepositoryEnrollmentStore: tachiyomi.core.provider.supplychain.ProviderRepositoryEnrollmentStore
    val providerArtifactStore: tachiyomi.core.provider.supplychain.ProviderArtifactStore
    val builtinIntegrationProviderRegistry: BuiltinIntegrationProviderRegistry
    val installedScriptProviderRegistry: InstalledScriptProviderRegistry
    val providerRegistry: ProviderRegistry
    val providerReadingGateway: ProviderReadingGateway

    @Provides
    fun providesNullableProviderChapterReading(
        resolver: ResolveProviderChapterReading,
    ): ResolveProviderChapterReading? = resolver

    @Provides
    fun providesNullableProviderChapterTorrent(
        preparer: PrepareProviderChapterTorrent,
    ): PrepareProviderChapterTorrent? = preparer

    val providerTorrentPreferences: ProviderTorrentPreferences
    val providerManagedFileStore: ProviderManagedFileStore
    val providerP2pJobManager: ProviderP2pJobManager
    val addonRepository: AddonRepository
    val readingSourceGateway: ReadingSourceGateway
    val addonSyncIntentRepository: AddonSyncIntentRepository
    val trackerManager: TrackerManager
    val accountRepository: AccountRepository
    val refreshUserLibraries: RefreshUserLibraries
    val callbackAccountRepository: DefaultSupabaseAccountRepository
    val supabaseSyncRuntime: SupabaseSyncRuntime
    val extensionManager: ExtensionManager
    val chapterCache: ChapterCache
    val downloadCache: DownloadCache

    val json: Json
    val networkHelper: NetworkHelper

    val getFavorites: GetFavorites
    val getCategories: GetCategories
    val resetViewerFlags: ResetViewerFlags
    val resetCategoryFlags: ResetCategoryFlags
    val addTracks: AddTracks
    val insertTrack: InsertTrack

    val getExtensionStoreCountAsFlow: GetExtensionStoreCountAsFlow

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(@Provides context: Context, @Provides @IsDebugBuild isDebugBuild: Boolean): AppGraph
    }
}
