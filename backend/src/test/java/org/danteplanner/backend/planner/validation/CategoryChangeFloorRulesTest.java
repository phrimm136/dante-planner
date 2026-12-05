package org.danteplanner.backend.planner.validation;

import org.danteplanner.backend.planner.repository.PlannerLockOutcome;
import org.danteplanner.backend.support.FakeAccountLocks;
import org.danteplanner.backend.support.OwnershipRows;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.Proofs;

import org.danteplanner.backend.planner.service.SaveOutcome;
import org.danteplanner.backend.planner.repository.PlannerContentRepository;
import tools.jackson.databind.ObjectMapper;
import org.danteplanner.backend.moderation.service.RestrictionCheckService;
import org.danteplanner.backend.planner.dto.UpsertPlannerRequest;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.exception.PlannerValidationException.ValidationError;
import org.danteplanner.backend.planner.exception.PlannerValidationException;
import org.danteplanner.backend.planner.gamedata.GameDataLoader;
import org.danteplanner.backend.planner.gamedata.GameDataRegistry;
import org.danteplanner.backend.planner.precondition.PlannerCategoryValidator;
import org.danteplanner.backend.planner.precondition.PlannerLimitValidator;
import org.danteplanner.backend.planner.precondition.PlannerOwnershipValidator;
import org.danteplanner.backend.planner.repository.PlannerRepository;
import org.danteplanner.backend.planner.repository.PlannerStatsRepository;
import org.danteplanner.backend.planner.service.PlannerAccessGuard;
import org.danteplanner.backend.planner.service.PlannerCommandService;
import org.danteplanner.backend.planner.sync.SyncVersionValidator;
import org.danteplanner.backend.planner.validation.floor.FloorRules;
import org.danteplanner.backend.support.FakeUsers;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.planner.validation.sinner.SinnerIdValidator;
import org.danteplanner.backend.support.UpsertRequests;
import org.danteplanner.backend.planner.sync.SyncVersionValidator.WriteMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class CategoryChangeFloorRulesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String STATIC_DATA = "../static/data";
    private static final String UNKNOWN_EGO_CONTENT = TestDataFactory.VALID_CONTENT.replace(
            "\"ZAYIN\":{\"id\":\"20101\"", "\"ZAYIN\":{\"id\":\"20199\"");
    private static final String FLOOR_SIX_NOT_AN_OBJECT_CONTENT = TestDataFactory.VALID_CONTENT.replace(
            "{\"themePackId\":\"1005\",\"difficulty\":0,\"giftIds\":[]}",
            "{\"themePackId\":\"1005\",\"difficulty\":0,\"giftIds\":[]},"
                    + "{\"themePackId\":\"1006\",\"difficulty\":1,\"giftIds\":[]},5");
    private static final String REPEATED_GIFT_CONTENT = TestDataFactory.VALID_CONTENT.replace(
            "\"giftIds\":[\"9002\"]", "\"giftIds\":[\"9002\",\"9002\"]");
    private static final String UNKNOWN_START_BUFF_CONTENT = TestDataFactory.VALID_CONTENT.replace(
            "\"selectedBuffIds\":[100,201]", "\"selectedBuffIds\":[400,201]");

    @Mock
    private PlannerRepository plannerRepository;


    @Mock

    private PlannerContentRepository contentRepository;

    @Mock
    private PlannerStatsRepository statsRepository;

    private final FakeUsers users = new FakeUsers();

    private final User owner = users.add(TestDataFactory.unsavedUser(1L));

    private PlannerCommandService commandService;

    @BeforeEach
    void setUp() {
        lenient().when(contentRepository.replaceAtVersion(any(), anyLong(), any())).thenReturn(1);
        lenient().when(contentRepository.replacePublishedAtVersion(any(), any(), anyLong(), any())).thenReturn(1);
        lenient().when(plannerRepository.lock(any())).thenAnswer(
                invocation -> new PlannerLockOutcome.Locked(Proofs.lockedPlanner(invocation.getArgument(0))));
        GameDataRegistry registry = new GameDataRegistry(new GameDataLoader(MAPPER), STATIC_DATA);
        registry.init();
        PlannerContentValidator contentValidator = new PlannerContentValidator(MAPPER,
                ValidatorGoldenCorpus.MAX_CONTENT_SIZE_BYTES, ValidatorGoldenCorpus.MAX_NOTE_SIZE_BYTES,
                registry, new SinnerIdValidator(), new FloorRules(registry));
        commandService = new PlannerCommandService(
                plannerRepository,
                contentRepository,
                new FakeAccountLocks(users),
                null,
                contentValidator,
                null,
                null,
                new PlannerAccessGuard(plannerRepository),
                new RestrictionCheckService(Clock.systemUTC()),
                new PlannerCategoryValidator(),
                new PlannerLimitValidator(),
                new PlannerOwnershipValidator(),
                new SyncVersionValidator(),
                MAPPER, Clock.systemUTC(),
                100,
                2);
    }

    private StoredPlanner stored(StoredPlanner planner) {
        when(plannerRepository.findAggregateForOwner(planner.id(), owner.getId()))
                .thenReturn(Optional.of(planner));
        lenient().when(plannerRepository.findOwnershipById(planner.id())).thenReturn(Optional.of(OwnershipRows.of(planner)));
        return planner;
    }

    private static List<String> missingFloors(int from, int to) {
        return IntStream.range(from, to)
                .mapToObj(floor -> "floorSelections[" + floor + "] must have a theme pack selected")
                .toList();
    }

    private static void assertRejectsFloorsFiveToFourteen(PlannerValidationException ex) {
        assertThat(ex.getStatusCode().value()).isEqualTo(400);
        assertThat(ex.getOriginalCode()).isEqualTo("VALIDATION_ERROR");
        assertThat(ex.getSubErrors())
                .filteredOn(error -> error.code().equals("INSUFFICIENT_FLOORS"))
                .extracting(ValidationError::message)
                .containsExactlyElementsOf(missingFloors(5, 15));
    }

    @Test
    void upsertPlanner_WhenAPublishedFiveFloorPlannerMovesToFifteenFloors_RejectsTheMissingFloors() {
        StoredPlanner planner = stored(TestDataFactory.planner(owner).published(true).build());

        assertThatThrownBy(() -> commandService.upsertPlanner(
                        owner.getId(), UUID.randomUUID(), planner.id(), UpsertRequests.resending(planner).category("15F").build(), WriteMode.CHECKED))
                .isInstanceOfSatisfying(PlannerValidationException.class,
                        CategoryChangeFloorRulesTest::assertRejectsFloorsFiveToFourteen);
        verify(contentRepository, never()).replaceAtVersion(any(), anyLong(), any());
    }

    @Test
    void upsertPlanner_WhenADraftOverAnUnknownEgoMovesToTenFloors_SkipsTheIdChecks() {
        StoredPlanner planner = stored(TestDataFactory.planner(owner).content(UNKNOWN_EGO_CONTENT).build());

        SaveOutcome saved = commandService.upsertPlanner(owner.getId(), UUID.randomUUID(), planner.id(),
                UpsertRequests.resending(planner).category("10F").build(), WriteMode.CHECKED);

        assertThat(saved.planner().content().category()).isEqualTo("10F");
        assertThat(saved.planner().content().json()).isEqualTo(UNKNOWN_EGO_CONTENT);
    }

    @Test
    void upsertPlanner_WhenACategoryChangeAlsoMovesTheContentVersion_RunsTheStartBuffChecks() {
        StoredPlanner planner = stored(TestDataFactory.planner(owner)
                .content(UNKNOWN_START_BUFF_CONTENT).contentVersion(6).build());
        UpsertPlannerRequest request = UpsertRequests.resending(planner).category("10F").contentVersion(7).build();

        assertThatThrownBy(() -> commandService.upsertPlanner(owner.getId(), UUID.randomUUID(), planner.id(), request, WriteMode.CHECKED))
                .isInstanceOfSatisfying(PlannerValidationException.class, ex -> {
                    assertThat(ex.getStatusCode().value()).isEqualTo(400);
                    assertThat(ex.getOriginalCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(ex.getSubErrors()).extracting(ValidationError::code)
                            .contains("UNKNOWN_STARTBUFF");
                });
    }

    @Test
    void upsertPlanner_WhenAPublishedPlannerWhoseStoredFloorSixIsNotAnObjectMovesToFifteenFloors_RejectsTheFloorType() {
        StoredPlanner planner = stored(TestDataFactory.planner(owner)
                .content(FLOOR_SIX_NOT_AN_OBJECT_CONTENT).published(true).build());

        assertThatThrownBy(() -> commandService.upsertPlanner(
                        owner.getId(), UUID.randomUUID(), planner.id(), UpsertRequests.resending(planner).category("15F").build(), WriteMode.CHECKED))
                .isInstanceOfSatisfying(PlannerValidationException.class, ex -> {
                    assertThat(ex.getStatusCode().value()).isEqualTo(400);
                    assertThat(ex.getSubErrors()).containsExactly(new ValidationError("INVALID_FIELD_TYPE", "floorSelections[6]",
                            "Field 'floorSelections[6]' has an invalid value: number 5"));
                });
        verify(contentRepository, never()).replaceAtVersion(any(), anyLong(), any());
    }

    @Test
    void upsertPlanner_WhenADraftWhoseStoredFloorRepeatsAGiftMovesToTenFloors_ReportsTheRepeat() {
        StoredPlanner planner = stored(TestDataFactory.planner(owner).content(REPEATED_GIFT_CONTENT).build());

        assertThatThrownBy(() -> commandService.upsertPlanner(
                        owner.getId(), UUID.randomUUID(), planner.id(), UpsertRequests.resending(planner).category("10F").build(), WriteMode.CHECKED))
                .isInstanceOfSatisfying(PlannerValidationException.class, ex ->
                        assertThat(ex.getSubErrors()).containsExactly(new ValidationError("DUPLICATE_EGOGIFT", "floorSelections[0].giftIds",
                                "Duplicate value '9002' in floorSelections[0].giftIds")));
        verify(contentRepository, never()).replaceAtVersion(any(), anyLong(), any());
    }
}
