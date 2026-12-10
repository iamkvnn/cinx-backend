package com.cinx.learning.community.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.learning.community.application.query.UserSummaryView;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Port: reads the display data of several users from the user service. */
public interface UserSummaryDirectory {
    ApiResponse<List<UserSummaryView>> getUsersByIds(List<String> ids);

    /**
     * Best-effort read by id, for display only: a user-service failure hides the names, it does not fail
     * the page. The empty result tolerates a null id in {@code get}. {@code what} names the caller in the log line.
     */
    static Map<String, UserSummaryView> bestEffort(UserSummaryDirectory users, Collection<String> ids, String what) {
        LinkedHashSet<String> userIds = ids.stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            ApiResponse<List<UserSummaryView>> response = users.getUsersByIds(List.copyOf(userIds));
            if (response == null || !response.success() || response.data() == null) {
                return Collections.emptyMap();
            }
            return response.data().stream()
                    .filter(user -> user.userId() != null)
                    .collect(Collectors.toMap(UserSummaryView::userId, Function.identity(), (first, second) -> first));
        } catch (Exception ex) {
            LoggerFactory.getLogger(UserSummaryDirectory.class).warn("Failed to fetch {} user summaries", what, ex);
            return Collections.emptyMap();
        }
    }
}
