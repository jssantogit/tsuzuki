package eu.kanade.presentation.tsuzuki.collections

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.collections.capability.CollectionFilterCapability
import tachiyomi.domain.tsuzuki.collections.capability.CollectionNumericScale
import tachiyomi.domain.tsuzuki.collections.capability.CollectionPagingCapability
import tachiyomi.domain.tsuzuki.collections.capability.CollectionPagingMode
import tachiyomi.domain.tsuzuki.collections.capability.CollectionProviderDescriptor
import tachiyomi.domain.tsuzuki.collections.capability.CollectionProviderScope
import tachiyomi.domain.tsuzuki.collections.capability.CollectionSortCapability
import tachiyomi.domain.tsuzuki.collections.capability.FilterExecutionMode
import tachiyomi.domain.tsuzuki.collections.capability.FilterOption
import tachiyomi.domain.tsuzuki.collections.capability.FilterPlacement
import tachiyomi.domain.tsuzuki.collections.capability.FilterValueSource
import tachiyomi.domain.tsuzuki.collections.capability.MultiValueMode
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortDirection
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortKey
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortSelection
import tachiyomi.domain.tsuzuki.collections.model.SortDirectionMode
import tachiyomi.domain.tsuzuki.collections.query.QueryField
import tachiyomi.domain.tsuzuki.collections.query.QueryOperator
import tachiyomi.domain.tsuzuki.collections.query.QueryValue

class ListBuilderDescriptorTest {

    @Test
    fun `numeric slider preserves native query units and exact endpoints`() {
        val decimal = CollectionNumericScale(0, 10, 10)
        val percentage = CollectionNumericScale(0, 100)
        decimal.sliderSteps shouldBe 99
        decimal.sliderText(7.1999998f) shouldBe "7.2"
        decimal.sliderText(10f) shouldBe "10"
        percentage.sliderText(84f) shouldBe "84"
        percentage.contains(84.63) shouldBe true
        decimal.contains(84.63) shouldBe false
        decimal.contains(Double.NaN) shouldBe false
    }

    @Test
    fun `range slider keeps untouched open bounds only when native operators permit them`() {
        val scale = CollectionNumericScale(0, 100)
        scale.rangeSliderBounds(70f..100f, null, null, true, true) shouldBe ("70" to "")
        scale.rangeSliderBounds(0f..80f, null, null, true, true) shouldBe ("" to "80")
        scale.rangeSliderBounds(0f..100f, null, null, true, true) shouldBe ("" to "")
        scale.rangeSliderBounds(70f..100f, null, 100.0, true, true) shouldBe ("70" to "100")
        scale.rangeSliderBounds(70f..100f, null, null, false, false) shouldBe ("70" to "100")
        scale.rangeSliderBounds(70f..90f, null, null, true, true) shouldBe ("70" to "90")
    }

    @Test
    fun `source choices come from registered descriptors and preserve current legacy provider only`() {
        val descriptors = listOf(
            descriptor("kitsu", quick = listOf(QueryField.STATUS)),
            descriptor("mangaupdates", quick = listOf(QueryField.GENRE)),
        )

        listBuilderProviderIds(descriptors, "kitsu") shouldContainExactly
            listOf("kitsu", "mangaupdates")
        listBuilderProviderIds(descriptors, "legacy") shouldContainExactly
            listOf("kitsu", "mangaupdates", "legacy")
    }

    @Test
    fun `no registered provider never fabricates a fallback source`() {
        listBuilderProviderIds(emptyList(), "") shouldBe emptyList()
        listBuilderProviderIds(emptyList(), "legacy") shouldBe listOf("legacy")
    }

    @Test
    fun `providers expose different quick fields without common denominator filtering`() {
        val kitsu = descriptor(
            "kitsu",
            quick = listOf(QueryField.STATUS, QueryField.WORK_TYPE, QueryField.GENRE),
        )
        val mal = descriptor(
            "mal",
            quick = listOf(QueryField.WORK_TYPE),
        )

        kitsu.visibleFilterFields(FilterPlacement.QUICK) shouldContainExactly
            listOf(QueryField.STATUS, QueryField.WORK_TYPE, QueryField.GENRE)
        mal.visibleFilterFields(FilterPlacement.QUICK) shouldContainExactly
            listOf(QueryField.WORK_TYPE)
    }

    @Test
    fun `fixed provider sort never fabricates reverse direction`() {
        val descriptor = CollectionProviderDescriptor(
            providerId = "mangaupdates",
            displayName = "MangaUpdates",
            scope = CollectionProviderScope.GLOBAL,
            filters = emptyList(),
            sorts = listOf(
                CollectionSortCapability(
                    key = CollectionSortKey.Provider("mangaupdates", "week_pos"),
                    label = "Weekly popularity",
                    directionMode = SortDirectionMode.FIXED_NATIVE,
                    defaultDirection = null,
                ),
            ),
            paging = CollectionPagingCapability(CollectionPagingMode.OFFSET, maxPageSize = 20),
        )

        descriptor.uiSortSelections() shouldBe listOf(
            CollectionSortSelection(
                key = CollectionSortKey.Provider("mangaupdates", "week_pos"),
                direction = null,
            ),
        )
    }

    @Test
    fun `numeric draft rejects invalid bounds and unsupported operators without clearing an existing filter`() {
        val filter = CollectionFilterCapability(
            id = "score",
            field = QueryField.SCORE,
            placement = FilterPlacement.QUICK,
            operators = setOf(QueryOperator.GREATER_OR_EQUAL, QueryOperator.BETWEEN),
            execution = setOf(FilterExecutionMode.REMOTE_EXACT),
            valueSource = FilterValueSource.DecimalRange,
            multiValueMode = MultiValueMode.SINGLE,
            numericScale = CollectionNumericScale(0, 10, 10),
        )
        filter.validNumericDraft("7.25", "", true) shouldBe true
        filter.validNumericDraft("7", "9", true) shouldBe true
        filter.validNumericDraft("", "", true) shouldBe true
        filter.validNumericDraft("9", "7", true) shouldBe false
        filter.validNumericDraft("80", "", true) shouldBe false
        filter.validNumericDraft("", "9", true) shouldBe false
        filter.validNumericDraft("NaN", "", true) shouldBe false
        filter.validNumericDraft("7.25", "", false) shouldBe false
    }

    @Test
    fun `advanced grouping preserves every declared advanced capability including custom fields`() {
        val fields = QueryField.Standard.entries + QueryField.Custom("test.native")
        val capabilities = descriptor("test", fields).filters.map {
            it.copy(placement = FilterPlacement.ADVANCED)
        }
        val quick = capabilities.first().copy(id = "quick", placement = FilterPlacement.QUICK)
        val groups = groupAdvancedCapabilities(capabilities + quick)

        groups.keys.toList() shouldBe AdvancedFilterGroup.entries
        groups.values.flatten().map { it.id }.sorted() shouldBe capabilities.map { it.id }.sorted()
        groups[AdvancedFilterGroup.PROVIDER] shouldBe listOf(capabilities.last())
        groups[AdvancedFilterGroup.CLASSIFICATION]?.map { it.field } shouldBe listOf(
            QueryField.GENRE,
            QueryField.TAG,
            QueryField.CATEGORY,
            QueryField.DEMOGRAPHIC,
        )
        groupAdvancedCapabilities(emptyList()) shouldBe emptyMap()
    }

    private fun descriptor(
        id: String,
        quick: List<QueryField>,
    ) = CollectionProviderDescriptor(
        providerId = id,
        displayName = id,
        scope = CollectionProviderScope.GLOBAL,
        filters = quick.mapIndexed { index, field ->
            CollectionFilterCapability(
                id = "filter_$index",
                field = field,
                placement = FilterPlacement.QUICK,
                operators = setOf(QueryOperator.EQUALS),
                execution = setOf(FilterExecutionMode.RESIDUAL_EXACT),
                valueSource = FilterValueSource.Static(
                    listOf(FilterOption("value", "Value", QueryValue.of("VALUE"))),
                ),
                multiValueMode = MultiValueMode.SINGLE,
            )
        },
        sorts = emptyList(),
        paging = CollectionPagingCapability(CollectionPagingMode.OFFSET, maxPageSize = 20),
    )
}
