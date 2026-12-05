package org.danteplanner.backend.repository;

import java.time.Instant;
import java.util.UUID;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.integration.SharedMySqlContainerSupport;
import org.danteplanner.backend.planner.repository.StoredPlanner;
import org.danteplanner.backend.planner.entity.PlannerEntityFilter;
import org.danteplanner.backend.planner.entity.PlannerEntityFilterId;
import org.danteplanner.backend.planner.entity.PlannerKeywordFilter;
import org.danteplanner.backend.planner.entity.PlannerKeywordFilterId;
import org.danteplanner.backend.planner.entity.PlannerSubscriptionId;
import org.danteplanner.backend.planner.entity.PlannerVote;
import org.danteplanner.backend.planner.entity.PlannerVoteId;
import org.danteplanner.backend.planner.entity.VoteType;
import org.danteplanner.backend.planner.repository.PlannerEntityFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerKeywordFilterRepository;
import org.danteplanner.backend.planner.repository.PlannerSubscriptionRepository;
import org.danteplanner.backend.planner.repository.PlannerVoteRepository;
import org.danteplanner.backend.shared.entity.ContentEntityType;
import org.danteplanner.backend.support.PlannerSeeds;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class CompositeIdIT extends SharedMySqlContainerSupport {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlannerSeeds plannerSeeds;

    @Autowired
    private PlannerVoteRepository voteRepository;

    @Autowired
    private PlannerSubscriptionRepository subscriptionRepository;

    @Autowired
    private PlannerEntityFilterRepository entityFilterRepository;

    @Autowired
    private PlannerKeywordFilterRepository keywordFilterRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private Long userId;
    private UUID plannerId;
    private Instant firstPublishedAt;

    @BeforeEach
    void setUp() {
        User user = TestDataFactory.createTestUser(userRepository, "composite-id@example.com");
        StoredPlanner planner = TestDataFactory.planner(user).published(true).save(plannerSeeds);
        userId = user.getId();
        plannerId = planner.id();
        firstPublishedAt = TestDataFactory.firstPublishedAt(planner);
    }

    @Test
    void vote_WhenAddressedByItsCompositeId_LoadsAndDeletes() {
        assertLoadsAndDeletes(voteRepository::findById, voteRepository::existsById, new PlannerVote(userId, plannerId, VoteType.UP),
                new PlannerVoteId(userId, plannerId));
    }

    @Test
    void subscription_WhenAddressedByItsCompositeId_LoadsAndDeletes() {
        plannerSeeds.subscribe(userId, plannerId);

        assertLoadsAndDeletes(subscriptionRepository::findById, subscriptionRepository::existsById,
                new PlannerSubscriptionId(userId, plannerId));
    }

    @Test
    void entityFilter_WhenAddressedByItsCompositeId_LoadsAndDeletes() {
        assertLoadsAndDeletes(entityFilterRepository::findById, entityFilterRepository::existsById,
                new PlannerEntityFilter(ContentEntityType.EGO_GIFT, 9001, firstPublishedAt, plannerId),
                new PlannerEntityFilterId(ContentEntityType.EGO_GIFT, 9001, firstPublishedAt, plannerId));
    }

    @Test
    void keywordFilter_WhenAddressedByItsCompositeId_LoadsAndDeletes() {
        assertLoadsAndDeletes(keywordFilterRepository::findById, keywordFilterRepository::existsById,
                new PlannerKeywordFilter("Burst", firstPublishedAt, plannerId),
                new PlannerKeywordFilterId("Burst", firstPublishedAt, plannerId));
    }

    private <T, I> void assertLoadsAndDeletes(Function<I, Optional<T>> find, Predicate<I> exists, T row, I id) {
        transactionTemplate.executeWithoutResult(status -> entityManager.persist(row));

        assertLoadsAndDeletes(find, exists, id);
    }

    private <T, I> void assertLoadsAndDeletes(Function<I, Optional<T>> find, Predicate<I> exists, I id) {
        assertThat(find.apply(id)).isPresent();
        transactionTemplate.executeWithoutResult(status -> entityManager.remove(find.apply(id).orElseThrow()));
        assertThat(exists.test(id)).isFalse();
    }
}
