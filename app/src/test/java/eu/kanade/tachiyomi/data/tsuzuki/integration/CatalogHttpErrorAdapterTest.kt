package eu.kanade.tachiyomi.data.tsuzuki.integration

import eu.kanade.tachiyomi.network.HttpException
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError

class CatalogHttpErrorAdapterTest {

    @Test
    fun `HTTP status is retained as typed catalog evidence`() {
        val error = HttpException(403).asCatalogError() as CatalogError.HttpError
        error.statusCode shouldBe 403
    }
}
