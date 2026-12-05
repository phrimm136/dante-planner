package org.danteplanner.backend.service;
import org.danteplanner.backend.planner.api.Visibility;
import org.danteplanner.backend.planner.repository.PlannerSubscriptionRepository;
import org.danteplanner.backend.planner.service.PlannerSubscriptionService;
import org.danteplanner.backend.moderation.repository.PlannerReportRepository;
import org.danteplanner.backend.planner.service.PublishedPlannerQueryService;
import org.danteplanner.backend.planner.precondition.CatalogReadValidator;

import org.danteplanner.backend.moderation.service.PlannerReportService;
import org.danteplanner.backend.planner.dto.CatalogQuery;
import org.danteplanner.backend.planner.dto.CatalogQuery.Shelf;
import org.danteplanner.backend.planner.dto.CatalogQuery.TextFilter;
import org.danteplanner.backend.planner.dto.PlannerCoreInfo;
import org.danteplanner.backend.planner.dto.PublicPlannerResponse;
import org.danteplanner.backend.planner.dto.PublishedPlannerDetailResponse;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerCatalog;
import org.danteplanner.backend.planner.entity.PlannerStats;
import org.danteplanner.backend.planner.entity.Upvote;
import org.danteplanner.backend.planner.entity.PlannerType;
import org.danteplanner.backend.planner.entity.PlannerVote;
import org.danteplanner.backend.planner.entity.VoteType;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.danteplanner.backend.planner.repository.CatalogPageSql;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PublishedPlannerRow;
import org.danteplanner.backend.planner.api.PlannerMiss;
import org.danteplanner.backend.planner.api.PlannerNotFoundException;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.freshness.ScopedRead;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.shared.security.Viewer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.danteplanner.backend.support.Rejections.assertRejected;
import org.danteplanner.backend.planner.service.PlannerAccessGuard;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;

/**
 * Unit tests for PublishedPlannerQueryService (public catalog read model:
 * published/recommended listings, search, and single-planner detail).
 */
@ExtendWith(MockitoExtension.class)
class PublishedPlannerQueryServiceTest {

    @Mock
    private PlannerRepository plannerRepository;

    @Mock
    private PlannerCatalogRepository catalogRepository;

    @Mock
    private PlannerVoteRepository plannerVoteRepository;

    @Mock
    private PlannerSubscriptionRepository subscriptionRepository;

    @Mock
    private PlannerReportRepository reportRepository;

    @Mock
    private PlannerStatsRepository plannerStatsRepository;

    private PublishedPlannerQueryService publishedQueryService;

    private User testUser;

    @BeforeEach
    void setUp() {
        PlannerAccessGuard accessGuard = new PlannerAccessGuard(plannerRepository);

        publishedQueryService = new PublishedPlannerQueryService(
                plannerRepository,
                catalogRepository,
                plannerVoteRepository,
                new PlannerSubscriptionService(subscriptionRepository, accessGuard, null, null, Clock.systemUTC()),
                new PlannerReportService(reportRepository, null, null, null, null),
                null,
                plannerStatsRepository,
                accessGuard,
                new CatalogReadValidator(),
                Clock.systemUTC()
        );

        testUser = TestDataFactory.unsavedUser(1L);
    }

    private PlannerCatalog catalogRow(String title, boolean recommended) {
        return PlannerCatalog.builder()
                .plannerId(UUID.randomUUID())
                .plannerType(PlannerType.MIRROR_DUNGEON)
                .category("5F")
                .title(title)
                .firstPublishedAt(Instant.now())
                .recommended(recommended)
                .build();
    }

    private void stubCatalogPage(Page<PlannerCatalog> page) {
        List<UUID> ids = page.getContent().stream().map(PlannerCatalog::getPlannerId).toList();
        when(catalogRepository.pageIds(any(CatalogPageSql.class))).thenReturn(ids);
        if (!ids.isEmpty()) {
            when(catalogRepository.findAllById(ids)).thenReturn(page.getContent());
        }
    }

    private Page<PlannerCatalog> pageOf(Pageable pageable, PlannerCatalog... rows) {
        return new PageImpl<>(List.of(rows), pageable, rows.length);
    }

    @Nested
    class PublishedListingTests {

        @Test
        void publishedListing_WhenRowsExist_ReturnsPage() {
            Pageable pageable = PageRequest.of(0, 10);
            stubCatalogPage(pageOf(pageable, catalogRow("Planner 1", false), catalogRow("Planner 2", false)));

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getTotalElements()).isEqualTo(2);
            assertThat(result.getContent().size()).isEqualTo(2);
        }

        @Test
        void publishedListing_WhenCategory_ComposesCategoryPredicate() {
            Pageable pageable = PageRequest.of(0, 10);
            PlannerCatalog inCategory = catalogRow("F5 Planner", false);
            stubCatalogPage(pageOf(pageable, inCategory));

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly("5F"), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getTotalElements()).isEqualTo(1);
            PublicPlannerResponse card = result.getContent().get(0);
            assertThat(card.id()).isEqualTo(inCategory.getPlannerId());
            assertThat(card.title()).isEqualTo("F5 Planner");
            assertThat(card.category()).isEqualTo("5F");
        }

        @Test
        void publishedListing_WhenNoRows_ReturnsEmpty() {
            Pageable pageable = PageRequest.of(0, 10);
            stubCatalogPage(new PageImpl<>(List.of(), pageable, 0));

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getTotalElements()).isEqualTo(0);
            assertThat(result.getContent()).isEmpty();
        }

        @Test
        void publishedListing_WhenALaterPageHasNoRows_AnswersItsPageMetadataWithoutReadingCoresStatsOrVotes() {
            Pageable pageable = PageRequest.of(2, 10);
            when(catalogRepository.pageIds(any(CatalogPageSql.class))).thenReturn(List.of());
            when(catalogRepository.totalOf(any(CatalogPageSql.class))).thenReturn(5L);

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null),
                            List.of(), Map.of()), pageable, new Viewer.Member(testUser.getId())).value();

            assertThat(result.getContent()).isEmpty();
            assertThat(result.getTotalElements()).isEqualTo(5);
            assertThat(result.getNumber()).isEqualTo(2);
            assertThat(result.getSize()).isEqualTo(10);
            verifyNoInteractions(plannerRepository, plannerStatsRepository, plannerVoteRepository);
        }

        @Test
        void publishedListing_WhenRowLacksStatsAndCore_DefaultsCountersToZero() {
            Pageable pageable = PageRequest.of(0, 10);
            PlannerCatalog row = catalogRow("Counterless", false);
            stubCatalogPage(pageOf(pageable, row));
            when(plannerRepository.findCoreInfoByIds(List.of(row.getPlannerId()))).thenReturn(List.of());
            when(plannerStatsRepository.findAllById(List.of(row.getPlannerId()))).thenReturn(List.of());

            PublicPlannerResponse card = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value()
                    .getContent().get(0);

            assertThat(card.upvotes()).isEqualTo(0);
            assertThat(card.viewCount()).isEqualTo(0);
            assertThat(card.commentCount()).isEqualTo(0L);
            assertThat(card.authorUsernameEpithet()).isNull();
            assertThat(card.authorUsernameSuffix()).isNull();
            assertThat(card.createdAt()).isNull();
        }
    }

    @Nested
    class RecommendedListingTests {

        @Test
        void recommendedListing_WhenRowsExist_ReturnsPage() {
            Pageable pageable = PageRequest.of(0, 10);
            stubCatalogPage(pageOf(pageable, catalogRow("High Votes", true), catalogRow("Medium Votes", true)));

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.RECOMMENDED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getTotalElements()).isEqualTo(2);
        }

        @Test
        void recommendedListing_WhenCategory_ComposesCategoryPredicate() {
            Pageable pageable = PageRequest.of(0, 10);
            PlannerCatalog inCategory = catalogRow("F10 Planner", true);
            stubCatalogPage(pageOf(pageable, inCategory));

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.RECOMMENDED, TextFilter.exactly("10F"), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getTotalElements()).isEqualTo(1);
            PublicPlannerResponse card = result.getContent().get(0);
            assertThat(card.id()).isEqualTo(inCategory.getPlannerId());
            assertThat(card.title()).isEqualTo("F10 Planner");
        }

        @Test
        void recommendedListing_WhenNoRows_ReturnsEmpty() {
            Pageable pageable = PageRequest.of(0, 10);
            stubCatalogPage(new PageImpl<>(List.of(), pageable, 0));

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.RECOMMENDED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getContent()).isEmpty();
        }
    }

    @Nested
    class GetPublishedPlannerTests {

        private StoredPlanner createPublishedPlannerWithId(UUID id) {
            return TestDataFactory.planner(testUser).id(id).published(true).build();
        }

        private void mockPublished(UUID plannerId) {
            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(createPublishedPlannerWithId(plannerId), TestDataFactory.profileOf(testUser), Visibility.SHOWN)));
            when(plannerStatsRepository.findById(plannerId))
                    .thenReturn(Optional.of(PlannerStats.builder()
                            .plannerId(plannerId)
                            .viewCount(10)
                            .build()));
        }

        private void mockUserContext(UUID plannerId) {
            when(plannerVoteRepository.findByUserIdAndPlannerId(testUser.getId(), plannerId))
                    .thenReturn(Optional.of(new PlannerVote(testUser.getId(), plannerId, VoteType.UP)));
            when(subscriptionRepository.existsByUserIdAndPlannerIdAndEnabledTrue(testUser.getId(), plannerId)).thenReturn(true);
            when(reportRepository.existsByUserIdAndPlannerId(testUser.getId(), plannerId)).thenReturn(false);
        }

        @Test
        void getPublishedPlanner_WhenAnonymous_ServesTheDetailUnderItsPlannerAndUserScopes() {
            UUID plannerId = UUID.randomUUID();
            mockPublished(plannerId);

            ScopedRead<PublishedPlannerDetailResponse> read = publishedQueryService.getPublishedPlanner(plannerId, new Viewer.Guest());

            assertThat(read.scopes()).containsExactlyInAnyOrder(
                    new FreshnessScope.Planner(plannerId), new FreshnessScope.User(testUser.getId()));
            assertThat(read.value().viewCount()).isEqualTo(10);
            assertThat(read.value().authorUsernameEpithet()).isEqualTo(testUser.getUsernameEpithet());
            assertThat(read.value().authorUsernameSuffix()).isEqualTo(testUser.getUsernameSuffix());
        }

        @Test
        void getPublishedPlanner_WhenAuthenticated_ServesTheViewerFlags() {
            UUID plannerId = UUID.randomUUID();
            mockPublished(plannerId);
            mockUserContext(plannerId);

            PublishedPlannerDetailResponse result =
                    publishedQueryService.getPublishedPlanner(plannerId, new Viewer.Member(testUser.getId())).value();

            assertThat(result.viewCount()).isEqualTo(10);
            assertThat(result.hasUpvoted()).isTrue();
            assertThat(result.isSubscribed()).isTrue();
            assertThat(result.hasReported()).isFalse();
            assertThat(result.authorUsernameEpithet()).isEqualTo(testUser.getUsernameEpithet());
            assertThat(result.authorUsernameSuffix()).isEqualTo(testUser.getUsernameSuffix());
        }

        @Test
        void getPublishedPlanner_WhenNoRow_ThrowsAbsent() {
            UUID plannerId = UUID.randomUUID();
            when(plannerRepository.findAggregateWithAuthor(plannerId)).thenReturn(Optional.empty());

            assertRejected(() -> publishedQueryService.getPublishedPlanner(plannerId, new Viewer.Guest()))
                    .withCode("PLANNER_NOT_FOUND")
                    .isInstanceOfSatisfying(PlannerNotFoundException.class,
                            thrown -> assertThat(thrown.miss()).isEqualTo(new PlannerMiss.Absent(plannerId)));
        }

        @Test
        void getPublishedPlanner_WhenRowIsUnpublished_ThrowsHiddenNamingTheOwner() {
            UUID plannerId = UUID.randomUUID();
            StoredPlanner draft = TestDataFactory.planner(testUser).id(plannerId).published(false).build();
            when(plannerRepository.findAggregateWithAuthor(plannerId))
                    .thenReturn(Optional.of(new PublishedPlannerRow(draft, TestDataFactory.profileOf(testUser), Visibility.HIDDEN)));

            assertRejected(() -> publishedQueryService.getPublishedPlanner(plannerId, new Viewer.Guest()))
                    .withCode("PLANNER_NOT_FOUND")
                    .isInstanceOfSatisfying(PlannerNotFoundException.class, thrown -> {
                        assertThat(thrown.miss()).isEqualTo(new PlannerMiss.Hidden(plannerId, testUser.getId()));
                        assertThat(thrown.scopes()).containsExactlyInAnyOrder(
                                new FreshnessScope.Planner(plannerId), new FreshnessScope.User(testUser.getId()));
                    });
        }
    }

    @Nested
    class SummaryProjectionTests {

        private static final long AUTHOR_ID = 77L;

        @Test
        void publishedListing_WhenAnonymous_ProjectsEveryCardField() {
            Pageable pageable = PageRequest.of(0, 10);
            PlannerCatalog row = catalogRow("Test Planner", false);
            UUID plannerId = row.getPlannerId();
            Instant createdAt = Instant.parse("2024-01-02T03:04:05Z");

            stubCatalogPage(pageOf(pageable, row));
            when(plannerRepository.findCoreInfoByIds(List.of(plannerId)))
                    .thenReturn(List.of(new PlannerCoreInfo(plannerId, AUTHOR_ID, createdAt, "W_CORP", "test1")));
            when(plannerStatsRepository.findAllById(List.of(plannerId)))
                    .thenReturn(List.of(PlannerStats.builder()
                            .plannerId(plannerId)
                            .viewCount(42)
                            .upvotes(7)
                            .commentCount(3)
                            .build()));

            ScopedRead<Page<PublicPlannerResponse>> read = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest());
            Page<PublicPlannerResponse> result = read.value();

            assertThat(read.scopes()).containsExactlyInAnyOrder(
                    new FreshnessScope.Global(), new FreshnessScope.User(AUTHOR_ID));
            assertThat(result.getTotalElements()).isEqualTo(1);
            PublicPlannerResponse card = result.getContent().get(0);
            assertThat(card.id()).isEqualTo(plannerId);
            assertThat(card.title()).isEqualTo("Test Planner");
            assertThat(card.category()).isEqualTo("5F");
            assertThat(card.plannerType()).isEqualTo(PlannerType.MIRROR_DUNGEON);
            assertThat(card.firstPublishedAt()).isEqualTo(row.getFirstPublishedAt());
            assertThat(card.authorUsernameEpithet()).isEqualTo("W_CORP");
            assertThat(card.authorUsernameSuffix()).isEqualTo("test1");
            assertThat(card.createdAt()).isEqualTo(createdAt);
            assertThat(card.viewCount()).isEqualTo(42);
            assertThat(card.upvotes()).isEqualTo(7);
            assertThat(card.commentCount()).isEqualTo(3L);
            assertThat(card.hasUpvoted()).isFalse();
        }
    }

    @Nested
    class SearchPlannersTests {

        @Test
        void searchPlanners_WhenAnonymousNoFilters_ReturnsPage() {
            // Arrange
            Pageable pageable = PageRequest.of(0, 10);
            PlannerCatalog row = catalogRow("Test Planner", false);
            Page<PlannerCatalog> rowPage = new PageImpl<>(List.of(row), pageable, 1);

            stubCatalogPage(rowPage);

            // Act
            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            // Assert
            assertThat(result.getTotalElements()).isEqualTo(1);
            PublicPlannerResponse card = result.getContent().get(0);
            assertThat(card.id()).isEqualTo(row.getPlannerId());
            assertThat(card.title()).isEqualTo("Test Planner");
            assertThat(card.hasUpvoted()).isFalse();
        }

        @Test
        void searchPlanners_WhenAPlannerLeftBetweenTheIdPageAndTheRowLoad_SkipsIt() {
            Pageable pageable = PageRequest.of(0, 10);
            PlannerCatalog left = catalogRow("Unpublished Meanwhile", false);
            PlannerCatalog kept = catalogRow("Still Published", false);
            when(catalogRepository.pageIds(any(CatalogPageSql.class)))
                    .thenReturn(List.of(left.getPlannerId(), kept.getPlannerId()));
            when(catalogRepository.findAllById(List.of(left.getPlannerId(), kept.getPlannerId())))
                    .thenReturn(List.of(kept));

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null),
                            List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getContent()).extracting(PublicPlannerResponse::id)
                    .containsExactly(kept.getPlannerId());
        }

        @Test
        void searchPlanners_WhenAFullIdPageLosesARow_ReportsTheCountedTotal() {
            Pageable pageable = PageRequest.of(0, 2);
            PlannerCatalog left = catalogRow("Unpublished Meanwhile", false);
            PlannerCatalog kept = catalogRow("Still Published", false);
            when(catalogRepository.pageIds(any(CatalogPageSql.class)))
                    .thenReturn(List.of(left.getPlannerId(), kept.getPlannerId()));
            when(catalogRepository.findAllById(List.of(left.getPlannerId(), kept.getPlannerId())))
                    .thenReturn(List.of(kept));
            when(catalogRepository.totalOf(any(CatalogPageSql.class))).thenReturn(7L);

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null),
                            List.of(), Map.of()), pageable, new Viewer.Guest()).value();

            assertThat(result.getContent()).extracting(PublicPlannerResponse::id)
                    .containsExactly(kept.getPlannerId());
            assertThat(result.getTotalElements()).isEqualTo(7);
        }

        @Test
        void searchPlanners_WhenTheSearchTermIsUnsearchable_AnswersAnEmptyPageWithoutARepositoryCall() {
            Pageable pageable = PageRequest.of(0, 10);

            Page<PublicPlannerResponse> result = publishedQueryService.searchPlanners(
                    new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank("a"),
                            List.of(), Map.of()), pageable, new Viewer.Member(testUser.getId())).value();

            assertThat(result.getContent()).isEmpty();
            assertThat(result.getTotalElements()).isZero();
            verifyNoInteractions(catalogRepository, plannerRepository, plannerStatsRepository, plannerVoteRepository);
        }

        @Test
        void malformedEntityFilterId_WhenParsed_IsRejectedNotSilentlyDropped() {
            // Arrange
            CatalogQuery query = new CatalogQuery(Shelf.ALL_PUBLISHED, TextFilter.exactly(null), TextFilter.nonBlank(null), List.of(),
                    Map.of(ContentEntityType.THEME_PACK, List.of("not-a-number")));

            // Act & Assert
            assertRejected(() -> publishedQueryService.searchPlanners(query, PageRequest.of(0, 10), new Viewer.Guest()))
                    .withViolation("INVALID_FILTER_ID")
                    .isInstanceOfSatisfying(PlannerValidationException.class,
                            thrown -> assertThat(thrown.getOriginalCode()).isEqualTo("INVALID_FILTER_ID"));
        }
    }

    @Test
    void fromCatalog_WhenThePlannerHasNoCoreInfo_LeavesItsCoreFieldsNull() {
        PlannerCatalog row = PlannerCatalog.builder().plannerId(UUID.randomUUID()).title("Deck").build();

        PublicPlannerResponse response = PublicPlannerResponse.fromCatalog(
                row, new PlannerCoreInfo.PlannerCore.Absent(), PlannerStats.builder().build(), Upvote.NONE);

        assertThat(response.authorUsernameEpithet()).isNull();
        assertThat(response.authorUsernameSuffix()).isNull();
        assertThat(response.createdAt()).isNull();
    }
}
