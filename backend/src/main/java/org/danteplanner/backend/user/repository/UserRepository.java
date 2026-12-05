package org.danteplanner.backend.user.repository;

import org.springframework.data.repository.Repository;

import org.danteplanner.backend.shared.lock.UnlockedByDecision;
import org.danteplanner.backend.user.api.AuthProviderType;
import org.danteplanner.backend.user.api.DeactivatedAccount;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.PurgeableAccount;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.api.UserRole;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.util.Assert;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends Repository<User, Long> {

    @UnlockedByDecision("the Spring Data write behind insert(), which sign-in uses to create the account row")
    <S extends User> S save(S entity);

    Optional<User> findById(Long id);

    List<User> findAllById(Iterable<Long> ids);

    boolean existsById(Long id);

    Optional<User> findByProviderAndProviderId(AuthProviderType provider, String providerId);

    Optional<User> findByProviderAndProviderIdAndDeletedAtIsNull(AuthProviderType provider, String providerId);

    List<User> findByPermanentDeleteScheduledAtBefore(Instant cutoff);

    Optional<User> findByIdAndDeletedAtIsNull(Long id);

    long countByRoleAndDeletedAtIsNull(UserRole role);

    List<User> findByDeletedAtIsNullAndIdNot(Long id);

    List<User> findByTimeoutUntilAfterAndDeletedAtIsNull(Instant now);

    Optional<User> findByUsernameSuffixAndDeletedAtIsNull(String usernameSuffix);

    @Modifying
    @UnlockedByDecision("the epithet is the account's own display choice, a conditional UPDATE no restriction gates")
    @Query("UPDATE User u SET u.usernameEpithet = :epithet, u.updatedAt = :now "
            + "WHERE u.id = :id AND u.deletedAt IS NULL")
    int changeEpithet(@Param("id") Long id, @Param("epithet") String epithet, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE User u SET u.role = :newRole, u.updatedAt = :now "
            + "WHERE u.id = :#{#target.userId()} AND u.deletedAt IS NULL AND u.role = :#{#target.role()}")
    int changeRole(@Param("target") OwnedAccount target, @Param("newRole") UserRole newRole,
            @Param("now") Instant now);

    @Modifying
    @Query("UPDATE User u SET u.timeoutUntil = :until, u.updatedAt = :now "
            + "WHERE u.id = :#{#target.userId()} AND u.deletedAt IS NULL")
    int timeOut(@Param("target") OwnedAccount target, @Param("until") Instant until, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE User u SET u.timeoutUntil = NULL, u.updatedAt = :now "
            + "WHERE u.id = :#{#target.userId()} AND u.deletedAt IS NULL")
    int clearTimeout(@Param("target") OwnedAccount target, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE User u SET u.bannedAt = :at, u.bannedBy = :#{#actor.userId()}, u.updatedAt = :at "
            + "WHERE u.id = :#{#target.userId()} AND u.deletedAt IS NULL")
    int ban(@Param("target") OwnedAccount target, @Param("actor") HeldAccount actor, @Param("at") Instant at);

    @Modifying
    @Query("UPDATE User u SET u.bannedAt = NULL, u.bannedBy = NULL, u.updatedAt = :now "
            + "WHERE u.id = :#{#target.userId()} AND u.deletedAt IS NULL")
    int unban(@Param("target") OwnedAccount target, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE User u SET u.deletedAt = :at, u.permanentDeleteScheduledAt = :scheduledAt, u.updatedAt = :at "
            + "WHERE u.id = :#{#account.userId()} AND u.deletedAt IS NULL")
    int softDelete(@Param("account") OwnedAccount account, @Param("at") Instant at,
            @Param("scheduledAt") Instant scheduledAt);

    @Modifying
    @Query("UPDATE User u SET u.deletedAt = NULL, u.permanentDeleteScheduledAt = NULL, u.updatedAt = :now "
            + "WHERE u.id = :#{#account.userId()} AND u.deletedAt IS NOT NULL")
    int reactivate(@Param("account") DeactivatedAccount account, @Param("now") Instant now);

    @Modifying
    @Query("DELETE FROM User u WHERE u.id = :#{#account.userId()}")
    void purge(@Param("account") PurgeableAccount account);

    @UnlockedByDecision("sign-in creates the account row, so no row exists yet to lock")
    default User insert(User user) {
        Assert.isNull(user.getId(), "insert() takes new rows only");
        return save(user);
    }
}
