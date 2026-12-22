package com.cinx.user.profile.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.exception.NotFoundException;
import com.cinx.user.AbstractMySqlContainerTest;
import com.cinx.user.profile.application.command.CreateUserCommand;
import com.cinx.user.profile.application.command.UpdateProfileCommand;
import com.cinx.user.profile.application.query.UserView;
import com.cinx.user.profile.domain.AccountType;
import com.cinx.user.profile.domain.Gender;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * A partial profile update over real MySQL: a null field keeps the stored value, an empty string clears the text, and
 * replacing the avatar removes the old file. Events and the file store are mocked.
 */
@Transactional
class ProfileUpdateIT extends AbstractMySqlContainerTest {

    @Autowired UserService users;
    @Autowired EntityManager em;

    private String id;

    @BeforeEach
    void aLearnerWithAFilledProfile() {
        when(storage.publicUrl(anyString())).thenAnswer(call -> "https://files.test/" + call.getArgument(0));
        id = "u-" + UUID.randomUUID();
        users.createUser(new CreateUserCommand(id, "Original", id + "@example.com", AccountType.STUDENT, Gender.FEMALE, "0900000001", "My bio", null));
        em.flush();
        em.clear();
    }

    @Test
    @Tag("TC-STU-11-01")
    void onlyTheFieldsSentChangeAndEveryOtherFieldKeepsItsStoredValue() {
        users.updateProfile(id, new UpdateProfileCommand("Renamed", null, null, null, null, null, null));
        em.flush();
        em.clear();

        UserView view = users.findByUserId(id);
        assertThat(view.name()).isEqualTo("Renamed");
        assertThat(view.gender()).isEqualTo(Gender.FEMALE);
        assertThat(view.phoneNumber()).isEqualTo("0900000001");
        assertThat(view.bio()).isEqualTo("My bio");
    }

    @Test
    @Tag("TC-STU-11-01")
    void anEmptyStringClearsTheTextWhileNullLeavesItAlone() {
        users.updateProfile(id, new UpdateProfileCommand(null, null, "", "", null, null, null));
        em.flush();
        em.clear();

        UserView view = users.findByUserId(id);
        assertThat(view.phoneNumber()).isEmpty();
        assertThat(view.bio()).isEmpty();
        assertThat(view.name()).isEqualTo("Original");
    }

    @Test
    @Tag("TC-STU-11-01")
    void aCommandWithEveryFieldNullChangesNothing() {
        UserView before = users.findByUserId(id);

        users.updateProfile(id, new UpdateProfileCommand(null, null, null, null, null, null, null));
        em.flush();
        em.clear();

        UserView after = users.findByUserId(id);
        assertThat(after.name()).isEqualTo(before.name());
        assertThat(after.bio()).isEqualTo(before.bio());
        assertThat(after.isReceivePushNotification()).isEqualTo(before.isReceivePushNotification());
        verify(storage, never()).deleteObject(anyString());
    }

    @Test
    @Tag("TC-STU-11-01")
    void thePushPreferenceCanBeSwitchedOffAgainWithoutTouchingTheName() {
        users.updateProfile(id, new UpdateProfileCommand(null, null, null, null, true, null, null));
        em.flush();
        em.clear();
        assertThat(users.findByUserId(id).isReceivePushNotification()).isTrue();

        users.updateProfile(id, new UpdateProfileCommand(null, null, null, null, false, null, null));
        em.flush();
        em.clear();

        assertThat(users.findByUserId(id).isReceivePushNotification()).isFalse();
        assertThat(users.findByUserId(id).name()).isEqualTo("Original");
    }

    @Test
    @Tag("TC-STU-11-01")
    void replacingTheAvatarDeletesTheOldFileOnceAndSendingTheSameKeyDeletesNothing() {
        users.updateProfile(id, new UpdateProfileCommand(null, null, null, null, null, "avatars/a.png", null));
        em.flush();
        em.clear();
        verify(storage, never()).deleteObject(anyString());

        users.updateProfile(id, new UpdateProfileCommand(null, null, null, null, null, "avatars/a.png", null));
        verify(storage, never()).deleteObject(anyString());

        users.updateProfile(id, new UpdateProfileCommand(null, null, null, null, null, "avatars/b.png", null));
        em.flush();
        em.clear();

        verify(storage).deleteObject("avatars/a.png");
        assertThat(users.findByUserId(id).avatarUrl()).isEqualTo("https://files.test/avatars/b.png");
    }

    @Test
    @Tag("TC-STU-11-01")
    void updatingAnUnknownProfileIsNotFound() {
        assertThatThrownBy(() -> users.updateProfile("missing-" + UUID.randomUUID(),
                new UpdateProfileCommand("x", null, null, null, null, null, null))).isInstanceOf(NotFoundException.class);
    }
}
