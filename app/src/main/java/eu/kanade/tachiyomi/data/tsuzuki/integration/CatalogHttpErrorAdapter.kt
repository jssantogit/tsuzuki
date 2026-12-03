package eu.kanade.tachiyomi.data.tsuzuki.integration

import eu.kanade.tachiyomi.network.HttpException
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError

/** Preserve HTTP status as typed catalog evidence so identity resolution can stop on refusals. */
internal fun Throwable.asCatalogError(): Throwable = when (this) {
    is HttpException -> CatalogError.HttpError(code, "HTTP $code")
    else -> this
}
