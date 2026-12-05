package org.danteplanner.backend.planner.service;

import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.service.UsersApiAdapter;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

import org.danteplanner.backend.planner.repository.PlannerContentRepository;
import org.danteplanner.backend.planner.api.Visibility;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.danteplanner.backend.planner.repository.PlannerModerationRepository;
import org.danteplanner.backend.planner.repository.PlannerPublicationRepository;
import org.danteplanner.backend.moderation.api.Listing;
import org.danteplanner.backend.moderation.api.ModeratedPlanner;
import org.danteplanner.backend.moderation.api.PlannerModerationOutcome;
import org.danteplanner.backend.planner.api.PlannerThread;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.repository.PlannerCatalogRepository;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.shared.failure.Option;
import org.danteplanner.backend.support.TestDataFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.danteplanner.backend.support.Rejections.assertRejected;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class PlannerModerationTargetAdapterTest {

    private static final Instant NOW = Instant.parse("2026-11-23T00:00:00Z");

    @Mock
    private PlannerRepository plannerRepository;


    @Mock

    private PlannerContentRepository contentRepository;

    @Mock
    private PlannerEntityFilterRepository entityFilterRepository;

    @Mock
    private PlannerKeywordFilterRepository keywordFilterRepository;

    @Mock
    private PlannerStatsRepository statsRepository;

    @Mock
    private PlannerCatalogRepository catalogRepository;

    @Mock
    private PlannerPublicationRepository publicationRepository;

    @Mock
    private PlannerModerationRepository moderationRepository;

    private PlannerModerationTargetAdapter adapter;

    private StoredPlanner planner;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        PlannerAccessGuard accessGuard = new PlannerAccessGuard(plannerRepository);
        PlannerCatalogService catalogService = new PlannerCatalogService(catalogRepository, plannerRepository,
                statsRepository, entityFilterRepository,
                keywordFilterRepository, null, objectMapper,
                10);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        PlannerCommandService commandService = new PlannerCommandService(plannerRepository, contentRepository, null,
                publicationRepository, null, null, catalogService, accessGuard, null, null, null, null, null,
                objectMapper, clock, 100, 2);
        PlannerPublishingService publishingService = new PlannerPublishingService(plannerRepository, null,
                statsRepository, publicationRepository, moderationRepository, commandService, null, catalogService,
                null, accessGuard, null, null, null, null, null, clock);
        adapter = new PlannerModerationTargetAdapter(publishingService, accessGuard);
        planner = TestDataFactory.planner(TestDataFactory.unsavedUser(1L))
                .title("Moderated Planner")
                .published(true)
                .build();
        lenient().when(plannerRepository.lock(any())).thenAnswer(
                invocation -> new PlannerLockOutcome.Locked(Proofs.lockedPlanner(invocation.getArgument(0))));
    }

    private static StaffMember moderator() {
        return StaffMember.parse(Proofs.heldAccount(UsersApiAdapter.toSummary(
                        TestDataFactory.user().id(7L).role(UserRole.MODERATOR).build())), UserRole.MODERATOR, NOW)
                .orElseThrow(refusal -> new IllegalStateException("not staff: " + refusal));
    }

    @Test
    void requirePublished_WhenThePlannerIsAbsent_RefusesAsTheAccessGuardDoes() {
        when(plannerRepository.findThread(planner.id())).thenReturn(Optional.empty());

        assertRejected(() -> adapter.requirePublished(planner.id())).withCode("PLANNER_NOT_FOUND");
    }

    @Test
    void requirePublished_WhenThePlannerIsVisible_ReturnsItsId() {
        when(plannerRepository.findThread(planner.id())).thenReturn(Optional.of(
                new PlannerThread(planner.id(), planner.userId(), Visibility.SHOWN)));

        assertThat(adapter.requirePublished(planner.id()).plannerId()).isEqualTo(planner.id());
    }

    @Test
    void takeDown_WhenWithdrawn_TakesThePlannerDownAndReturnsIt() {
        withdrawalAppliesTo(planner);

        ModeratedPlanner result = applied(adapter.takeDown(moderator(), planner.id()));

        verify(moderationRepository).takeDown(any(), eq(NOW));
        verify(publicationRepository).unpublish(any());
        assertThat(result.id()).isEqualTo(planner.id());
        assertThat(result.title()).isEqualTo("Moderated Planner");
    }

    @Test
    void unpublish_WhenWithdrawn_UnpublishesWithoutTakingDownAndReturnsIt() {
        withdrawalAppliesTo(planner);

        ModeratedPlanner result = applied(adapter.unpublish(moderator(), planner.id()));

        verifyNoInteractions(moderationRepository);
        verify(publicationRepository).unpublish(any());
        assertThat(result.id()).isEqualTo(planner.id());
        assertThat(result.title()).isEqualTo("Moderated Planner");
    }

    private void withdrawalAppliesTo(StoredPlanner target) {
        when(plannerRepository.findAggregate(target.id())).thenReturn(Optional.of(target));
        when(publicationRepository.unpublish(any())).thenReturn(1);
    }

    @Test
    void hideFromRecommended_WhenListingChanges_HidesWithTheModeratorAndReason() {
        when(plannerRepository.findAggregate(planner.id())).thenReturn(Optional.of(planner));
        when(moderationRepository.hide(any(), any(), eq("spam"), eq(NOW))).thenReturn(1);

        ModeratedPlanner result = applied(adapter.hideFromRecommended(moderator(), planner.id(), "spam"));

        assertThat(result.listing()).isEqualTo(new Listing.Hidden(new Option.Some<>(7L), "spam", NOW));
    }

    @Test
    void unhideFromRecommended_WhenListingChanges_ClearsTheHiddenState() {
        when(plannerRepository.findAggregate(planner.id())).thenReturn(Optional.of(planner));
        when(moderationRepository.unhide(any())).thenReturn(1);

        ModeratedPlanner result = applied(adapter.unhideFromRecommended(moderator(), planner.id()));

        assertThat(result.id()).isEqualTo(planner.id());
        assertThat(result.listing()).isEqualTo(new Listing.Listed());
    }

    @Test
    void unhideFromRecommended_WhenThePlannerIsListed_AnswersAlreadyInStateAndRefreshesNothing() {
        when(plannerRepository.findAggregate(planner.id())).thenReturn(Optional.of(planner));

        assertThat(adapter.unhideFromRecommended(moderator(), planner.id())).isEqualTo(
                new PlannerModerationOutcome.AlreadyInState(
                        new ModeratedPlanner(planner.id(), "Moderated Planner", new Listing.Listed())));
        verifyNoInteractions(catalogRepository);
    }

    private static ModeratedPlanner applied(PlannerModerationOutcome outcome) {
        return switch (outcome) {
            case PlannerModerationOutcome.Applied(ModeratedPlanner planner) -> planner;
            case PlannerModerationOutcome.AlreadyInState already ->
                    throw new AssertionError("expected an applied change, got " + already);
        };
    }

    @Test
    void upvoteCount_WhenDelegateCounts_ReturnsTheDelegateCount() {
        when(statsRepository.upvotesOf(planner.id())).thenReturn(42);

        assertThat(adapter.upvoteCount(planner.id())).isEqualTo(42);
    }
}
