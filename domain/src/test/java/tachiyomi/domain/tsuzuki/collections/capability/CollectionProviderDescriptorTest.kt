package tachiyomi.domain.tsuzuki.collections.capability

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortDirection
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortKey
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortSelection
import tachiyomi.domain.tsuzuki.collections.model.SortDirectionMode
import tachiyomi.domain.tsuzuki.collections.query.QueryField
import tachiyomi.domain.tsuzuki.collections.query.QueryOperator
import tachiyomi.domain.tsuzuki.collections.query.QueryValue

class CollectionProviderDescriptorTest {

    private val statusFilter = CollectionFilterCapability(
        id = "status",
        field = QueryField.STATUS,
        placement = FilterPlacement.QUICK,
        operators = setOf(QueryOperator.EQUALS),
        execution = setOf(FilterExecutionMode.REMOTE_EXACT),
        valueSource = FilterValueSource.Static(
            listOf(FilterOption("ongoing", "Ongoing", QueryValue.of("ONGOING"))),
        ),
        multiValueMode = MultiValueMode.SINGLE,
    )

    @Test
    fun `descriptor reports executable field operator pairs`() {
        val descriptor = descriptor(filters = listOf(statusFilter))

        descriptor.supports(
            QueryField.STATUS,
            QueryOperator.EQUALS,
            FilterExecutionMode.REMOTE_EXACT,
        ) shouldBe true
        descriptor.supports(
            QueryField.STATUS,
            QueryOperator.CONTAINS,
            FilterExecutionMode.REMOTE_EXACT,
        ) shouldBe false
    }

    @Test
    fun `static descriptor rejects values it does not advertise`() {
        val descriptor = descriptor(filters = listOf(statusFilter))

        descriptor.supports(
            field = QueryField.STATUS,
            operator = QueryOperator.EQUALS,
            value = QueryValue.of("ONGOING"),
            executionMode = FilterExecutionMode.REMOTE_EXACT,
        ) shouldBe true
        descriptor.supports(
            field = QueryField.STATUS,
            operator = QueryOperator.EQUALS,
            value = QueryValue.of("PAUSED"),
            executionMode = FilterExecutionMode.REMOTE_EXACT,
        ) shouldBe false
    }

    @Test
    fun `sort descriptor validates requested direction`() {
        val descriptor = descriptor(
            sorts = listOf(
                CollectionSortCapability(
                    key = CollectionSortKey.Standard.POPULARITY,
                    label = "Popularity",
                    directionMode = SortDirectionMode.DESC_ONLY,
                    defaultDirection = CollectionSortDirection.DESC,
                ),
            ),
        )

        descriptor.supports(
            CollectionSortSelection(
                CollectionSortKey.Standard.POPULARITY,
                CollectionSortDirection.DESC,
            ),
        ) shouldBe true
        descriptor.supports(
            CollectionSortSelection(
                CollectionSortKey.Standard.POPULARITY,
                CollectionSortDirection.ASC,
            ),
        ) shouldBe false
    }

    @Test
    fun `provider custom fields must be namespaced to provider`() {
        shouldThrow<IllegalArgumentException> {
            descriptor(
                filters = listOf(
                    statusFilter.copy(
                        id = "translated",
                        field = QueryField.Custom("hikka.only_translated"),
                    ),
                ),
            )
        }
    }

    @Test
    fun `provider sort must belong to declaring provider`() {
        shouldThrow<IllegalArgumentException> {
            descriptor(
                sorts = listOf(
                    CollectionSortCapability(
                        key = CollectionSortKey.Provider("hikka", "native_score"),
                        label = "Hikka Score",
                        directionMode = SortDirectionMode.ASC_DESC,
                        defaultDirection = CollectionSortDirection.DESC,
                    ),
                ),
            )
        }
    }

    @Test
    fun `duplicate filter ids fail closed`() {
        shouldThrow<IllegalArgumentException> {
            descriptor(filters = listOf(statusFilter, statusFilter))
        }
    }

    @Test
    fun `numeric scale is opt in and cannot be attached to a static filter`() {
        statusFilter.numericScale shouldBe null
        shouldThrow<IllegalArgumentException> {
            statusFilter.copy(numericScale = CollectionNumericScale(0, 10))
        }
        val rating = statusFilter.copy(
            field = QueryField.SCORE,
            valueSource = FilterValueSource.DecimalRange,
            numericScale = CollectionNumericScale(0, 100),
        )
        rating.numericScale?.contains(84.63) shouldBe true
        rating.numericScale?.contains(101.0) shouldBe false
        shouldThrow<IllegalArgumentException> {
            CollectionNumericScale(10, 0)
        }
    }

    private fun descriptor(
        filters: List<CollectionFilterCapability> = emptyList(),
        sorts: List<CollectionSortCapability> = emptyList(),
    ) = CollectionProviderDescriptor(
        providerId = "kitsu",
        displayName = "Kitsu",
        scope = CollectionProviderScope.GLOBAL,
        filters = filters,
        sorts = sorts,
        paging = CollectionPagingCapability(
            mode = CollectionPagingMode.OFFSET,
            maxPageSize = 20,
            preferredPageSize = 20,
        ),
    )
}
