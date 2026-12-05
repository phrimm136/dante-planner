package org.danteplanner.backend.admin.service;

import org.danteplanner.backend.moderation.api.ModerationActionType;
import org.danteplanner.backend.moderation.api.ModerationTargetType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.danteplanner.backend.moderation.api.StaffAdmission;
import org.danteplanner.backend.moderation.api.StaffMember;
import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.ActorAndTarget;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.RoleChange;
import org.danteplanner.backend.user.api.RoleShift;
import org.danteplanner.backend.user.api.UserMiss;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.api.UserSummary;
import org.danteplanner.backend.user.api.Users;
import org.danteplanner.backend.shared.freshness.FreshnessScope;
import org.danteplanner.backend.shared.freshness.ScopedRead;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.danteplanner.backend.moderation.api.ModerationAudit;

import java.util.Set;

/**
 * Service for administrative operations.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AdminService {

    private final Users users;
    private final AccountLocks accountLocks;
    private final StaffAdmission staffAdmission;
    private final ModerationAudit auditService;

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public UserSummary changeRole(Long actorId, Long targetId, UserRole newRole) {
        ActorAndTarget locked = accountLocks.lockActorAndTarget(actorId, targetId);
        StaffMember staff = staffAdmission.admit(locked.actor(), UserRole.ADMIN);
        OwnedAccount target = locked.target().orElseThrow(() -> new UserNotFoundException(targetId));
        RoleChange change = users.changeRole(staff.held(), target, newRole);
        UserRole oldRole = change.previousRole();
        UserSummary updated = change.user();

        switch (RoleShift.of(oldRole, newRole)) {
            case DEMOTED -> {
                audit(staff, updated, ModerationActionType.DEMOTE, oldRole, newRole);
                log.info("User {} demoted from {} to {} by admin {}", targetId, oldRole, newRole, actorId);
            }
            case PROMOTED -> {
                audit(staff, updated, ModerationActionType.PROMOTE, oldRole, newRole);
                log.info("User {} role changed from {} to {} by admin {}",
                        targetId, oldRole, newRole, actorId);
            }
            case SAME -> throw new IllegalStateException(
                    "role change of user " + targetId + " kept the role " + newRole);
        }

        return updated;
    }

    private void audit(StaffMember actor, UserSummary target, ModerationActionType action,
            UserRole oldRole, UserRole newRole) {
        auditService.record(actor, target.publicId().toString(), action,
                ModerationTargetType.USER, oldRole + " -> " + newRole);
    }

    @Transactional(readOnly = true)
    public ScopedRead<UserRole> getUserRole(Long userId) {
        UserSummary user = users.findActiveById(userId)
                .orElseThrow(() -> new UserMiss(userId));
        return new ScopedRead<>(user.role(), Set.of(new FreshnessScope.User(userId)));
    }
}
