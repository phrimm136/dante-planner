package org.danteplanner.backend.user.validation;

import java.util.Arrays;

import org.danteplanner.backend.support.Proofs;
import org.danteplanner.backend.support.ProofScope;
import org.danteplanner.backend.support.TestDataFactory;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.api.UserRole;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;
import org.danteplanner.backend.user.service.UsersApiAdapter;
import org.danteplanner.backend.user.validation.RoleChangeValidator.AllowedRoleChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.danteplanner.backend.support.Rejections.assertRejected;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, ProofScope.class})
class RoleChangeValidatorTest {

    @Mock
    private UserRepository userRepository;

    private RoleChangeValidator validator;

    @BeforeEach
    void setUp() {
        validator = new RoleChangeValidator(userRepository);
    }

    @Test
    void requireCanChangeRole_WhenNewRoleOutranksActor_ThrowsForbidden() {
        assertRejected(() -> changeOfAnother(UserRole.MODERATOR, UserRole.NORMAL, UserRole.ADMIN))
                .withCode("FORBIDDEN")
                .satisfies(rejection -> assertThat(rejection.getMessage())
                        .isEqualTo("Cannot grant role higher than your own"));
    }

    @Test
    void requireCanChangeRole_WhenTargetIsOfEqualRank_ThrowsForbidden() {
        assertRejected(() -> changeOfAnother(UserRole.ADMIN, UserRole.ADMIN, UserRole.MODERATOR))
                .withCode("FORBIDDEN")
                .satisfies(rejection -> assertThat(rejection.getMessage())
                        .isEqualTo("Cannot modify user of equal or higher rank"));
    }

    @Test
    void requireCanChangeRole_WhenAnAdminDemotesThemselfBesideAnotherActiveAdmin_Allows() {
        when(userRepository.countByRoleAndDeletedAtIsNull(UserRole.ADMIN)).thenReturn(2L);

        assertThatCode(() -> changeOfSelf(UserRole.ADMIN, UserRole.NORMAL)).doesNotThrowAnyException();
    }

    @Test
    void requireCanChangeRole_WhenTheLastActiveAdminDemotesThemself_ThrowsLastAdministrator() {
        when(userRepository.countByRoleAndDeletedAtIsNull(UserRole.ADMIN)).thenReturn(1L);

        assertRejected(() -> changeOfSelf(UserRole.ADMIN, UserRole.NORMAL))
                .withCode("LAST_ADMINISTRATOR")
                .satisfies(rejection -> assertThat(rejection.getMessage())
                        .isEqualTo("Another active administrator must remain"));
    }

    @Test
    void requireCanChangeRole_WhenNoAdministratorIsDemoted_AllowsWithoutCounting() {
        assertThatCode(() -> changeOfAnother(UserRole.ADMIN, UserRole.NORMAL, UserRole.MODERATOR))
                .doesNotThrowAnyException();
    }

    @Test
    void requireCanChangeRole_WhenAllowed_CarriesTheNewRole() {
        AllowedRoleChange allowed = changeOfAnother(UserRole.ADMIN, UserRole.NORMAL, UserRole.MODERATOR);

        assertThat(allowed.getNewRole()).isEqualTo(UserRole.MODERATOR);
    }

    @Test
    void requireCanChangeRole_WhenBothRankRulesRefuse_NamesTheGrantedRoleFirst() {
        assertRejected(() -> changeOfAnother(UserRole.MODERATOR, UserRole.ADMIN, UserRole.ADMIN))
                .satisfies(rejection -> assertThat(rejection.getMessage())
                        .isEqualTo("Cannot grant role higher than your own"));
    }

    @Test
    void requireCanChangeRole_WhenAnAdminKeepsTheirOwnRole_RefusesWithoutCounting() {
        assertRejected(() -> changeOfSelf(UserRole.ADMIN, UserRole.ADMIN))
                .withCode("ROLE_UNCHANGED");
        verifyNoInteractions(userRepository);
    }

    @Test
    void requireCanChangeRole_WhenAModeratorDemotesThemself_AllowsWithoutCounting() {
        assertThatCode(() -> changeOfSelf(UserRole.MODERATOR, UserRole.NORMAL)).doesNotThrowAnyException();
        verifyNoInteractions(userRepository);
    }

    @Test
    void requireCanChangeRole_WhenTheActorIsBelowModerator_RefusesEveryChangeOfEveryTarget() {
        lenient().when(userRepository.countByRoleAndDeletedAtIsNull(UserRole.ADMIN)).thenReturn(2L);
        UserRole[] roles = UserRole.values();

        Arrays.stream(roles).filter(actor -> !actor.hasRankAtLeast(UserRole.MODERATOR)).forEach(actor -> {
            Arrays.stream(roles).forEach(newRole -> {
                assertRejected(() -> changeOfSelf(actor, newRole))
                        .withCode(newRole == actor ? "ROLE_UNCHANGED" : "FORBIDDEN");
                Arrays.stream(roles).forEach(target -> assertRejected(() -> changeOfAnother(actor, target, newRole))
                        .withCode("FORBIDDEN"));
            });
        });
    }

    @Test
    void requireDeletable_WhenTheLastActiveAdminWithdraws_ThrowsLastAdministrator() {
        User admin = TestDataFactory.unsavedUser(UserRole.ADMIN);
        when(userRepository.countByRoleAndDeletedAtIsNull(UserRole.ADMIN)).thenReturn(1L);

        assertRejected(() -> validator.requireDeletable(Proofs.ownedAccount(admin.getId(), admin.getRole())))
                .withCode("LAST_ADMINISTRATOR");
    }

    @Test
    void requireDeletable_WhenAnotherActiveAdminRemains_ReturnsTheAdmin() {
        User admin = TestDataFactory.unsavedUser(UserRole.ADMIN);
        when(userRepository.countByRoleAndDeletedAtIsNull(UserRole.ADMIN)).thenReturn(2L);

        assertThat(validator.requireDeletable(Proofs.ownedAccount(admin.getId(), admin.getRole())).getUserId()).isEqualTo(admin.getId());
    }

    @Test
    void requireDeletable_WhenTheUserIsNotAnAdmin_ReturnsTheUserWithoutCounting() {
        User member = TestDataFactory.unsavedUser(UserRole.NORMAL);

        assertThat(validator.requireDeletable(Proofs.ownedAccount(member.getId(), member.getRole())).getUserId()).isEqualTo(member.getId());
        verifyNoInteractions(userRepository);
    }

    private AllowedRoleChange changeOfAnother(UserRole actorRole, UserRole targetRole, UserRole newRole) {
        HeldAccount actor = Proofs.heldAccount(UsersApiAdapter.toSummary(TestDataFactory.unsavedUser(actorRole)));
        OwnedAccount target = Proofs.ownedAccount(UsersApiAdapter.toSummary(TestDataFactory.unsavedUser(targetRole)));
        return validator.requireCanChangeRole(actor, target, newRole);
    }

    private AllowedRoleChange changeOfSelf(UserRole role, UserRole newRole) {
        OwnedAccount self = Proofs.ownedAccount(TestDataFactory.unsavedUser(role).getId(), role);
        return validator.requireCanChangeRole(self.asHeld(), self, newRole);
    }
}
