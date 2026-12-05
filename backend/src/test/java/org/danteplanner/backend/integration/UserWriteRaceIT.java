package org.danteplanner.backend.integration;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import org.danteplanner.backend.moderation.service.UserModerationService;
import org.danteplanner.backend.support.Hang;
import org.danteplanner.backend.support.LockWaits;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.support.RoleChanges;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.Users;
import org.danteplanner.backend.user.dto.UpdateUserSettingsRequest;
import org.danteplanner.backend.user.dto.UserSettingsResponse;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.repository.UserSettingsRepository;
import org.danteplanner.backend.user.service.UserAccountLifecycleService;
import org.danteplanner.backend.user.service.UserService;
import org.danteplanner.backend.user.service.UserSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.danteplanner.backend.support.Rejections.assertRejected;

class UserWriteRaceIT extends ExclusiveDatabaseSupport {

    @Autowired
    private UserService userService;

    @Autowired
    private UserSettingsService userSettingsService;

    @Autowired
    private UserModerationService userModerationService;

    @Autowired
    private UserAccountLifecycleService lifecycleService;

    @Autowired
    private Users users;

    @Autowired
    private AccountLocks accountLocks;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserSettingsRepository userSettingsRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ExecutorService racer = Executors.newSingleThreadExecutor();

    private TransactionTemplate concurrently;

    private TransactionTemplate readCommitted;
    private User owner;
    private User admin;

    @BeforeEach
    void setUp() {
        concurrently = new TransactionTemplate(transactionManager);
        concurrently.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        concurrently.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        owner = TestDataFactory.createTestUser(userRepository, "write-race-owner@example.com");
        admin = TestDataFactory.createAdmin(userRepository, "write-race-admin@example.com");
    }

    @AfterEach
    void stopRacer() {
        racer.shutdownNow();
    }

    @Test
    void updateUsernameEpithet_WhenABanCommitsAfterTheRead_KeepsTheBan() {
        afterABanCommits(() -> userService.updateUsernameEpithet(owner.getId(), "NAIVE"));

        assertBanned();
        assertThat(column("username_epithet", String.class)).isEqualTo("NAIVE");
    }

    @Test
    void updateUsernameEpithet_WhenTheAccountIsSoftDeleted_RefusesAsDeletedAndKeepsTheEpithet() {
        lifecycleService.deleteAccount(owner.getId());
        String before = column("username_epithet", String.class);

        assertRejected(() -> userService.updateUsernameEpithet(owner.getId(), "NAIVE")).withCode("UNAUTHORIZED");

        assertThat(column("username_epithet", String.class)).isEqualTo(before);
    }

    @Test
    void changeRole_WhenABanCommitsAfterTheRead_KeepsTheBan() {
        afterABanCommits(() -> RoleChanges.changeRole(accountLocks, users, admin.getId(), owner.getId(),
                UserRole.MODERATOR));

        assertBanned();
        assertThat(column("role", String.class)).isEqualTo("MODERATOR");
    }

    @Test
    void deleteAccount_WhenABanCommitsAfterTheRead_KeepsTheBan() {
        afterABanCommits(() -> lifecycleService.deleteAccount(owner.getId()));

        assertBanned();
        assertThat(column("deleted_at IS NOT NULL", Boolean.class)).isTrue();
    }

    @Test
    void reactivateAccount_WhenABanCommitsAfterTheRead_KeepsTheBan() {
        lifecycleService.deleteAccount(owner.getId());

        readCommitted.executeWithoutResult(status -> {
            assertThat(userRepository.findById(owner.getId())).isPresent();
            concurrently.executeWithoutResult(other -> jdbcTemplate.update(
                    "UPDATE users SET banned_at = NOW(), banned_by = ? WHERE id = ?", admin.getId(), owner.getId()));
            lifecycleService.reactivateAccount(owner.getId());
        });

        assertBanned();
        assertThat(column("deleted_at IS NULL AND permanent_delete_scheduled_at IS NULL", Boolean.class)).isTrue();
    }

    @Test
    void banUser_WhenADeletionCommitsAfterTheRead_AnswersNotFoundAndKeepsTheDeletion() {
        refusedWhileHeld(() -> lifecycleService.deleteAccount(owner.getId()),
                () -> userModerationService.banUser(admin.getId(), owner.getId(), "spam"),
                "the ban's conditional update waiting for the deletion");

        assertThat(column("deleted_at IS NOT NULL", Boolean.class)).isTrue();
        assertThat(column("banned_at IS NULL", Boolean.class)).isTrue();
        assertThat(auditRows()).isZero();
    }

    @Test
    void timeoutUser_WhenABanCommitsAfterTheRead_KeepsTheBan() {
        afterABanCommits(() -> userModerationService.timeoutUser(admin.getId(), owner.getId(), 60, "spam"));

        assertBanned();
        assertThat(column("timeout_until IS NOT NULL", Boolean.class)).isTrue();
    }

    @Test
    void timeoutUser_WhenAPromotionHoldsTheTarget_WaitsAndTimesOutThePromotedRow() throws Exception {
        appliedAfterAPromotion(() -> userModerationService.timeoutUser(admin.getId(), owner.getId(), 60, "spam"));

        assertThat(column("timeout_until IS NOT NULL", Boolean.class)).isTrue();
    }

    @Test
    void removeTimeout_WhenAPromotionHoldsTheTarget_WaitsAndClearsThePromotedRow() throws Exception {
        userModerationService.timeoutUser(admin.getId(), owner.getId(), 60, "spam");

        appliedAfterAPromotion(() -> userModerationService.removeTimeout(admin.getId(), owner.getId(), "served"));

        assertThat(column("timeout_until IS NULL", Boolean.class)).isTrue();
    }

    @Test
    void banUser_WhenAPromotionHoldsTheTarget_WaitsAndBansThePromotedRow() throws Exception {
        appliedAfterAPromotion(() -> userModerationService.banUser(admin.getId(), owner.getId(), "spam"));

        assertBanned();
    }

    @Test
    void unbanUser_WhenAPromotionHoldsTheTarget_WaitsAndUnbansThePromotedRow() throws Exception {
        userModerationService.banUser(admin.getId(), owner.getId(), "spam");

        appliedAfterAPromotion(() -> userModerationService.unbanUser(admin.getId(), owner.getId(), "appeal"));

        assertThat(column("banned_at IS NULL", Boolean.class)).isTrue();
    }

    @Test
    void timeoutUser_WhenAPromotionToTheModeratorsRankHoldsTheTarget_WaitsAndIsRefusedByTheCommittedRole() {
        User moderator = TestDataFactory.createModerator(userRepository, "write-race-moderator@example.com");
        int audited = auditRows();

        CompletableFuture<Object> refused = LockWaits.secondWaitsForFirst(readCommitted, jdbcTemplate, racer,
                () -> RoleChanges.changeRole(accountLocks, users, admin.getId(), owner.getId(), UserRole.MODERATOR),
                () -> userModerationService.timeoutUser(moderator.getId(), owner.getId(), 60, "spam"),
                "the moderator's timeout waiting for the promotion");

        assertRejected(() -> {
            try {
                Hang.get(refused, "the timeout settling after the promotion committed");
            } catch (ExecutionException failure) {
                throw failure.getCause();
            }
        }).withCode("FORBIDDEN");
        assertThat(column("role", String.class)).isEqualTo("MODERATOR");
        assertThat(column("timeout_until IS NULL", Boolean.class)).isTrue();
        assertThat(auditRows()).isEqualTo(audited);
    }

    @Test
    void changeRole_WhenABanHoldsTheTarget_WaitsAndChangesTheBannedRow() throws Exception {
        Hang.get(LockWaits.secondWaitsForFirst(readCommitted, jdbcTemplate, racer,
                () -> userModerationService.banUser(admin.getId(), owner.getId(), "spam"),
                () -> RoleChanges.changeRole(accountLocks, users, admin.getId(), owner.getId(), UserRole.MODERATOR),
                "the promotion waiting for the ban"), "the promotion settling after the ban committed");

        assertBanned();
        assertThat(column("role", String.class)).isEqualTo("MODERATOR");
    }

    @Test
    void timeoutUser_WhenTheModeratorsIdIsBelowTheTarget_TimesOutTheTarget() {
        User moderator = TestDataFactory.createModerator(userRepository, "write-race-low-moderator@example.com");
        User target = TestDataFactory.createTestUser(userRepository, "write-race-high-member@example.com");

        userModerationService.timeoutUser(moderator.getId(), target.getId(), 60, "spam");

        assertThat(columnOf(target, "timeout_until IS NOT NULL", Boolean.class)).isTrue();
        assertThat(auditRowsOf(target)).isOne();
    }

    @Test
    void timeoutUser_WhenTheModeratorsIdIsAboveTheTarget_TimesOutTheTarget() {
        User target = TestDataFactory.createTestUser(userRepository, "write-race-low-member@example.com");
        User moderator = TestDataFactory.createModerator(userRepository, "write-race-high-moderator@example.com");

        userModerationService.timeoutUser(moderator.getId(), target.getId(), 60, "spam");

        assertThat(columnOf(target, "timeout_until IS NOT NULL", Boolean.class)).isTrue();
        assertThat(auditRowsOf(target)).isOne();
    }

    @Test
    void banUser_WhenTheActorsDemotionHoldsTheActorBelowTheTarget_WaitsAndIsRefusedAndWritesNothing() {
        User actor = TestDataFactory.createAdmin(userRepository, "write-race-low-actor@example.com");
        User target = TestDataFactory.createTestUser(userRepository, "write-race-high-target@example.com");

        refusedWhileTheActorsDemotionHoldsTheRow(actor, target);
    }

    @Test
    void banUser_WhenTheActorsDemotionHoldsTheActorAboveTheTarget_WaitsAndIsRefusedAndWritesNothing() {
        User target = TestDataFactory.createTestUser(userRepository, "write-race-low-target@example.com");
        User actor = TestDataFactory.createAdmin(userRepository, "write-race-high-actor@example.com");

        refusedWhileTheActorsDemotionHoldsTheRow(actor, target);
    }

    @Test
    void banUser_WhenItHoldsTheActorBelowTheTarget_TheDemotionWaitsForIt() throws Exception {
        User actor = TestDataFactory.createAdmin(userRepository, "write-race-low-actor@example.com");
        User target = TestDataFactory.createTestUser(userRepository, "write-race-high-target@example.com");

        demotionWaitsForTheBan(actor, target);
    }

    @Test
    void banUser_WhenItHoldsTheActorAboveTheTarget_TheDemotionWaitsForIt() throws Exception {
        User target = TestDataFactory.createTestUser(userRepository, "write-race-low-target@example.com");
        User actor = TestDataFactory.createAdmin(userRepository, "write-race-high-actor@example.com");

        demotionWaitsForTheBan(actor, target);
    }

    @Test
    void deleteAccount_WhenRepeated_ReturnsTheFirstScheduleAndKeepsTheColumns() {
        Instant first = lifecycleService.deleteAccount(owner.getId());
        User deleted = userRepository.findById(owner.getId()).orElseThrow();

        Instant second = lifecycleService.deleteAccount(owner.getId());

        assertThat(second).isCloseTo(first, within(1, ChronoUnit.SECONDS));
        assertThat(userRepository.findById(owner.getId()).orElseThrow()).usingRecursiveComparison().isEqualTo(deleted);
    }

    @Test
    void reactivateAccount_WhenTheAccountIsActive_ChangesNothing() {
        User before = userRepository.findById(owner.getId()).orElseThrow();

        lifecycleService.reactivateAccount(owner.getId());

        assertThat(userRepository.findById(owner.getId()).orElseThrow()).usingRecursiveComparison().isEqualTo(before);
    }

    @Test
    void updateSettings_WhenTheAccountIsSoftDeleted_RefusesAsDeletedAndKeepsTheSettings() {
        UserSettingsResponse before = userSettingsService.updateSettings(owner.getId(),
                new UpdateUserSettingsRequest(null, true, null, null));
        lifecycleService.deleteAccount(owner.getId());

        assertRejected(() -> userSettingsService.updateSettings(owner.getId(),
                new UpdateUserSettingsRequest(null, false, false, false))).withCode("UNAUTHORIZED");

        assertThat(storedSettings()).isEqualTo(before);
    }

    @Test
    void updateSettings_WhenOneFieldIsSent_LeavesTheOthers() {
        userSettingsService.updateSettings(owner.getId(), new UpdateUserSettingsRequest(true, false, null, true));

        UserSettingsResponse response = userSettingsService.updateSettings(owner.getId(),
                new UpdateUserSettingsRequest(null, null, false, null));

        assertThat(response).isEqualTo(new UserSettingsResponse(true, true, false, false, true));
        assertThat(storedSettings()).isEqualTo(response);
    }

    @Test
    void updateSettings_WhenASyncChoiceCommitsAfterTheRead_KeepsTheChoice() {
        userSettingsService.getOrCreateEntity(owner.getId());

        transactionTemplate.executeWithoutResult(status -> {
            assertThat(userSettingsRepository.findByUserId(owner.getId())).isPresent();
            concurrently.executeWithoutResult(other -> userSettingsService.updateSettings(owner.getId(),
                    new UpdateUserSettingsRequest(true, null, null, null)));
            userSettingsService.updateSettings(owner.getId(),
                    new UpdateUserSettingsRequest(null, false, null, null));
        });

        assertThat(storedSettings()).isEqualTo(new UserSettingsResponse(true, true, false, true, false));
    }

    @Test
    void updateSettings_WhenTwoFirstUpdatesRace_LeavesOneRowHoldingBoth() throws Exception {
        CompletableFuture<UserSettingsResponse> second = transactionTemplate.execute(status -> {
            userSettingsService.updateSettings(owner.getId(),
                    new UpdateUserSettingsRequest(null, false, null, null));
            CompletableFuture<UserSettingsResponse> racing = CompletableFuture.supplyAsync(
                    () -> userSettingsService.updateSettings(owner.getId(),
                            new UpdateUserSettingsRequest(null, null, false, null)), racer);
            LockWaits.await(jdbcTemplate, 1, racing::isDone, "the second first-time update waiting for the first");
            return racing;
        });

        assertThat(Hang.get(second, "the second first-time update settling"))
                .isEqualTo(new UserSettingsResponse(false, false, false, false, false));
        assertThat(storedSettings()).isEqualTo(new UserSettingsResponse(false, false, false, false, false));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_settings WHERE user_id = ?",
                Integer.class, owner.getId())).isEqualTo(1);
    }

    @RepeatedTest(20)
    void updateSettings_WhenFourFirstUpdatesRace_LeavesOneRowHoldingEveryField() throws Exception {
        List<UpdateUserSettingsRequest> requests = List.of(
                new UpdateUserSettingsRequest(true, null, null, null),
                new UpdateUserSettingsRequest(null, false, null, null),
                new UpdateUserSettingsRequest(null, null, false, null),
                new UpdateUserSettingsRequest(null, null, null, true));
        CyclicBarrier barrier = new CyclicBarrier(requests.size());
        ExecutorService pool = Executors.newFixedThreadPool(requests.size());
        try {
            List<Future<UserSettingsResponse>> updates = requests.stream()
                    .map(request -> pool.submit(() -> {
                        Hang.await(barrier, "every first-time update reaching the barrier");
                        return userSettingsService.updateSettings(owner.getId(), request);
                    }))
                    .toList();
            for (Future<UserSettingsResponse> update : updates) {
                Hang.get(update, "a first-time update settling");
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(storedSettings()).isEqualTo(new UserSettingsResponse(true, true, false, false, true));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_settings WHERE user_id = ?",
                Integer.class, owner.getId())).isEqualTo(1);
    }

    @Test
    void getOrCreateEntity_WhenTheRowIsCreated_HoldsTheDefaultsTheReadAnswers() {
        UserSettingsResponse defaults = userSettingsService.getSettings(owner.getId()).value();

        userSettingsService.getOrCreateEntity(owner.getId());

        assertThat(storedSettings()).isEqualTo(defaults);
    }

    @Test
    void settingsRead_WhenTheRowIsInsertedBeforeANoOpUpsertAtTheDefaultIsolation_MissesTheRow() {
        SettingsInterleaving seen = afterTheRowIsInsertedAndANoOpUpsert(transactionTemplate);

        assertThat(seen.isolation()).isEqualTo("REPEATABLE-READ");
        assertThat(seen.upserted()).isEqualTo(1);
        assertThat(seen.plainRead()).as("the no-op upsert wrote no row version the snapshot would show").isFalse();
    }

    @Test
    void settingsRead_WhenTheRowIsInsertedBeforeANoOpUpsertAtReadCommitted_SeesTheRow() {
        SettingsInterleaving seen = afterTheRowIsInsertedAndANoOpUpsert(readCommitted);

        assertThat(seen.isolation()).isEqualTo("READ-COMMITTED");
        assertThat(seen.upserted()).isEqualTo(1);
        assertThat(seen.plainRead()).isTrue();
    }

    private record SettingsInterleaving(String isolation, int upserted, boolean plainRead) {
    }

    private SettingsInterleaving afterTheRowIsInsertedAndANoOpUpsert(TransactionTemplate reader) {
        return reader.execute(status -> {
            assertThat(userSettingsRepository.findByUserId(owner.getId())).isEmpty();
            concurrently.executeWithoutResult(other -> jdbcTemplate.update(
                    "INSERT INTO user_settings (user_id) VALUES (?)", owner.getId()));
            int upserted = userSettingsRepository.insertDefaults(owner.getId());
            return new SettingsInterleaving(
                    jdbcTemplate.queryForObject("SELECT @@transaction_isolation", String.class),
                    upserted,
                    userSettingsRepository.findByUserId(owner.getId()).isPresent());
        });
    }

    @Test
    void getOrCreateEntity_WhenTheUserDoesNotExist_AnswersNotFound() {
        assertRejected(() -> userSettingsService.getOrCreateEntity(Long.MAX_VALUE)).withCode("USER_NOT_FOUND");
    }

    private void afterABanCommits(Runnable write) {
        readCommitted.executeWithoutResult(status -> {
            assertThat(userRepository.findById(owner.getId())).isPresent();
            concurrently.executeWithoutResult(other ->
                    userModerationService.banUser(admin.getId(), owner.getId(), "spam"));
            write.run();
        });
    }

    private void appliedAfterAPromotion(Supplier<Object> restriction) throws Exception {
        int audited = auditRows();

        Hang.get(LockWaits.secondWaitsForFirst(readCommitted, jdbcTemplate, racer,
                () -> RoleChanges.changeRole(accountLocks, users, admin.getId(), owner.getId(), UserRole.MODERATOR),
                restriction, "the restriction waiting for the promotion"),
                "the restriction settling after the promotion committed");

        assertThat(column("role", String.class)).isEqualTo("MODERATOR");
        assertThat(auditRows()).isEqualTo(audited + 1);
    }

    private void refusedWhileHeld(Runnable holder, Supplier<Object> restriction, String what) {
        CompletableFuture<Object> refused = LockWaits.secondWaitsForFirst(readCommitted, jdbcTemplate, racer,
                holder, restriction, what);

        assertRejected(() -> {
            try {
                Hang.get(refused, what + " settling");
            } catch (ExecutionException failure) {
                throw failure.getCause();
            }
        }).withCode("USER_NOT_FOUND");
    }

    private void refusedWhileTheActorsDemotionHoldsTheRow(User actor, User target) {
        CompletableFuture<Object> refused = LockWaits.secondWaitsForFirst(readCommitted, jdbcTemplate, racer,
                () -> RoleChanges.changeRole(accountLocks, users, actor.getId(), actor.getId(), UserRole.MODERATOR),
                () -> userModerationService.banUser(actor.getId(), target.getId(), "spam"),
                "the ban waiting for the actor's demotion");

        assertRejected(() -> {
            try {
                Hang.get(refused, "the ban settling after the demotion committed");
            } catch (ExecutionException failure) {
                throw failure.getCause();
            }
        }).withCode("FORBIDDEN");

        assertThat(columnOf(actor, "role", String.class)).isEqualTo("MODERATOR");
        assertThat(columnOf(target, "banned_at IS NULL", Boolean.class)).isTrue();
        assertThat(auditRowsOf(target)).isZero();
    }

    private void demotionWaitsForTheBan(User actor, User target) throws Exception {
        Hang.get(LockWaits.secondWaitsForFirst(readCommitted, jdbcTemplate, racer,
                () -> userModerationService.banUser(actor.getId(), target.getId(), "spam"),
                () -> RoleChanges.changeRole(accountLocks, users, actor.getId(), actor.getId(), UserRole.MODERATOR),
                "the actor's demotion waiting for the ban"), "the demotion settling after the ban committed");

        assertThat(columnOf(actor, "role", String.class)).isEqualTo("MODERATOR");
        assertThat(columnOf(target, "banned_by", Long.class)).isEqualTo(actor.getId());
        assertThat(auditRowsOf(target)).isEqualTo(1);
    }

    private int auditRows() {
        return auditRowsOf(owner);
    }

    private int auditRowsOf(User target) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM moderation_actions WHERE target_uuid = ?",
                Integer.class, target.getPublicId().toString());
    }

    private <T> T columnOf(User user, String expression, Class<T> type) {
        return jdbcTemplate.queryForObject("SELECT " + expression + " FROM users WHERE id = ?", type, user.getId());
    }

    private void assertBanned() {
        assertThat(column("banned_at IS NOT NULL", Boolean.class))
                .as("the ban committed after the write read the row")
                .isTrue();
        assertThat(column("banned_by", Long.class)).isEqualTo(admin.getId());
    }

    private UserSettingsResponse storedSettings() {
        return UserSettingsResponse.fromEntity(userSettingsRepository.findByUserId(owner.getId()).orElseThrow());
    }

    private <T> T column(String expression, Class<T> type) {
        return jdbcTemplate.queryForObject("SELECT " + expression + " FROM users WHERE id = ?", type, owner.getId());
    }
}
