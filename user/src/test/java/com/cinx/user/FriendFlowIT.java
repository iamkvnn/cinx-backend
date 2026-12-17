package com.cinx.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.user.friend.application.FriendService;
import com.cinx.user.friend.domain.FriendRequestStatus;
import com.cinx.user.profile.application.IUserService;
import com.cinx.user.profile.application.command.CreateUserCommand;
import com.cinx.user.profile.domain.AccountType;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Friend request, accept, duplicate and unfriend over a real MySQL (F-10 social part, F-11). */
class FriendFlowIT extends AbstractMySqlContainerTest {
    @Autowired FriendService friends;
    @Autowired IUserService users;

    @Test
    void requestAcceptedBecomesAFriendshipOnBothSides() {
        String a = learner("Alice");
        String b = learner("Bob");

        var sent = friends.send(a, b);
        assertThat(sent.status()).isEqualTo(FriendRequestStatus.PENDING);
        assertThat(friends.requests(b, true)).extracting("userId").containsExactly(a);

        friends.accept(b, sent.id());

        assertThat(friends.friends(a, null, 20).items()).extracting("userId").containsExactly(b);
        assertThat(friends.friends(b, null, 20).items()).extracting("userId").containsExactly(a);
        assertThatThrownBy(() -> friends.send(a, b)).isInstanceOf(ConflictException.class);
    }

    @Test
    void crossRequestsAcceptEachOther() {
        String a = learner("Carol");
        String b = learner("Dan");
        friends.send(a, b);

        assertThat(friends.send(b, a).status()).isEqualTo(FriendRequestStatus.ACCEPTED);
        assertThat(friends.friendIdsOf(a)).containsExactly(b);
    }

    @Test
    void cannotbefriendYourselfOrRepeatAPendingRequest() {
        String a = learner("Eve");
        String b = learner("Finn");

        assertThatThrownBy(() -> friends.send(a, a)).isInstanceOf(BadRequestException.class);
        friends.send(a, b);
        assertThatThrownBy(() -> friends.send(a, b)).isInstanceOf(ConflictException.class);
    }

    @Test
    void unfriendRemovesTheFriendshipForBoth() {
        String a = learner("Gina");
        String b = learner("Hugo");
        friends.accept(b, friends.send(a, b).id());

        friends.unfriend(a, b);

        assertThat(friends.friendIdsOf(a)).isEmpty();
        assertThat(friends.friendIdsOf(b)).isEmpty();
    }

    private String learner(String name) {
        String id = UUID.randomUUID().toString();
        users.createUser(new CreateUserCommand(id, name, id + "@cinx.test", AccountType.STUDENT, null, null, null, null));
        return id;
    }
}
