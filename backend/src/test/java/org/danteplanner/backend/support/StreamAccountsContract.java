package org.danteplanner.backend.support;

import org.junit.jupiter.api.Test;

import org.danteplanner.backend.shared.sse.StreamAccountProvider;
import org.danteplanner.backend.user.api.UserNotFoundException;
import org.danteplanner.backend.user.entity.User;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public interface StreamAccountsContract {

    long UNKNOWN_USER_ID = Long.MAX_VALUE;

    StreamAccountProvider accounts();

    User persisted(User user);

    @Test
    default void accountOf_WhenTheUserIsLive_AnswersItsSuffix() {
        User user = persisted(UsersContract.newUser().build());

        assertThat(accounts().accountOf(user.getId())).isEqualTo(user.getUsernameSuffix());
    }

    @Test
    default void accountOf_WhenTheUserIsDeleted_ThrowsUserNotFound() {
        User user = persisted(UsersContract.deletedUser().build());

        assertThatThrownBy(() -> accounts().accountOf(user.getId()))
                .isInstanceOf(UserNotFoundException.class)
                .hasMessage("User not found with id: " + user.getId());
    }

    @Test
    default void accountOf_WhenTheIdIsUnknown_ThrowsUserNotFound() {
        assertThatThrownBy(() -> accounts().accountOf(UNKNOWN_USER_ID))
                .isInstanceOf(UserNotFoundException.class)
                .hasMessage("User not found with id: " + UNKNOWN_USER_ID);
    }
}
