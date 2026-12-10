package com.cinx.user.profile.api.mapper;

import com.cinx.user.instructor.api.dto.InstructorLookupDto;
import com.cinx.user.instructor.api.dto.request.InstructorApplicationRequest;
import com.cinx.user.instructor.api.dto.request.TerminatePartnershipRequest;
import com.cinx.user.profile.api.dto.CreateUserRequest;
import com.cinx.user.profile.api.dto.LearnerProfileDto;
import com.cinx.user.profile.api.dto.UpdateProfileRequest;
import com.cinx.user.profile.api.dto.UserDto;
import com.cinx.user.profile.api.dto.request.LearnerProfileAnswersRequest;
import com.cinx.user.profile.api.dto.request.LearnerProfileRequest;
import com.cinx.user.profile.api.dto.request.OnboardProfileRequest;
import com.cinx.user.profile.application.command.CreateUserCommand;
import com.cinx.user.profile.application.command.InstructorApplicationCommand;
import com.cinx.user.profile.application.command.LearnerProfileAnswers;
import com.cinx.user.profile.application.command.OnboardProfileCommand;
import com.cinx.user.profile.application.command.SaveLearnerProfileCommand;
import com.cinx.user.profile.application.command.TerminatePartnershipCommand;
import com.cinx.user.profile.application.command.UpdateProfileCommand;
import com.cinx.user.profile.application.query.InstructorLookup;
import com.cinx.user.profile.application.query.LearnerProfileView;
import com.cinx.user.profile.application.query.UserView;
import com.cinx.user.profile.domain.AccountType;
import com.cinx.user.profile.domain.ContentLanguage;
import com.cinx.user.profile.domain.Gender;
import com.cinx.user.profile.domain.InstructorApplicationStatus;
import com.cinx.user.profile.domain.LearnerLevel;
import com.cinx.user.profile.domain.LearnerProfileStatus;
import com.cinx.user.profile.domain.LearningGoal;
import com.cinx.user.profile.domain.PartnershipTerminationReasonType;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UserMapperTest {
    private final UserMapper mapper = new UserMapperImpl();
    private final LocalDateTime t = LocalDateTime.of(2026, 1, 2, 3, 4);

    @Test
    void userViewKeepsEveryFieldAndHidesTheCvAddress() {
        UserView view = new UserView("u1", "Ann", "a@x.io", Gender.FEMALE, true, true, "av", "09", "bio", "secret-cv-url",
                t, t.plusDays(1), t.plusDays(2), t.plusDays(3), t.plusDays(4), PartnershipTerminationReasonType.OTHER,
                "detail", true, InstructorApplicationStatus.REJECTED, false, true, t.plusDays(5), "no experience");

        UserDto dto = mapper.toDto(view);

        assertThat(dto.userId()).isEqualTo("u1");
        assertThat(dto.email()).isEqualTo("a@x.io");
        assertThat(dto.gender()).isEqualTo(Gender.FEMALE);
        assertThat(dto.hasCv()).isTrue();
        assertThat(dto.effectsEnabled()).isFalse();
        assertThat(dto.isPartnershipTerminated()).isTrue();
        assertThat(dto.partnershipTerminationReasonType()).isEqualTo(PartnershipTerminationReasonType.OTHER);
        assertThat(dto.instructorApplicationStatus()).isEqualTo(InstructorApplicationStatus.REJECTED);
        assertThat(dto.instructorApplicationRejectionReason()).isEqualTo("no experience");
        assertThat(dto.instructorApplicationSubmittedAt()).isEqualTo(t.plusDays(5));
        assertThat(dto.lastAccessAt()).isEqualTo(t.plusDays(2));
        assertThat(dto.toString()).doesNotContain("secret-cv-url");
    }

    @Test
    void nullInputsMapToNull() {
        assertThat(mapper.toDto((UserView) null)).isNull();
        assertThat(mapper.toDto((InstructorLookup) null)).isNull();
        assertThat(mapper.toCommand((CreateUserRequest) null)).isNull();
        assertThat(mapper.toCommand((UpdateProfileRequest) null)).isNull();
        assertThat(mapper.toCommand((OnboardProfileRequest) null)).isNull();
        assertThat(mapper.toCommand((LearnerProfileAnswersRequest) null)).isNull();
        assertThat(mapper.toCommand((LearnerProfileRequest) null)).isNull();
        assertThat(mapper.toDto((LearnerProfileView) null)).isNull();
        assertThat(mapper.toCommand((InstructorApplicationRequest) null)).isNull();
        assertThat(mapper.toCommand((TerminatePartnershipRequest) null)).isNull();
    }

    @Test
    void instructorLookupIsCopied() {
        InstructorLookupDto dto = mapper.toDto(new InstructorLookup("i1", "Bob", "http://a"));

        assertThat(dto).isEqualTo(new InstructorLookupDto("i1", "Bob", "http://a"));
    }

    @Test
    void createUserRequestBecomesCommand() {
        CreateUserCommand c = mapper.toCommand(new CreateUserRequest("u1", "Ann", "a@x.io", AccountType.INSTRUCTOR,
                Gender.MALE, "09", "bio", "cv"));

        assertThat(c).isEqualTo(new CreateUserCommand("u1", "Ann", "a@x.io", AccountType.INSTRUCTOR, Gender.MALE, "09", "bio", "cv"));
    }

    @Test
    void updateProfileRequestKeepsNullsSoTheyLeaveStoredValuesAlone() {
        UpdateProfileCommand c = mapper.toCommand(new UpdateProfileRequest("Ann", null, null, null, false, "av", null));

        assertThat(c.name()).isEqualTo("Ann");
        assertThat(c.gender()).isNull();
        assertThat(c.isReceivePushNotification()).isFalse();
        assertThat(c.avatarFileKey()).isEqualTo("av");
        assertThat(c.cvFileKey()).isNull();
    }

    @Test
    void onboardRequestCarriesTopicsPoliciesAndTheNestedAnswers() {
        OnboardProfileRequest request = new OnboardProfileRequest("Ann", Gender.FEMALE, "09", "bio", "cv", List.of("c1", "c2"),
                List.of("p1"), new LearnerProfileAnswersRequest(LearningGoal.SKILL_UP, LearnerLevel.BASIC, 30, ContentLanguage.EN));

        OnboardProfileCommand c = mapper.toCommand(request);

        assertThat(c.preferredCategoryIds()).containsExactly("c1", "c2");
        assertThat(c.acceptedPolicyIds()).containsExactly("p1");
        assertThat(c.learningProfile()).isEqualTo(new LearnerProfileAnswers(LearningGoal.SKILL_UP, LearnerLevel.BASIC, 30, ContentLanguage.EN));
        assertThat(mapper.toCommand(new OnboardProfileRequest("Ann", null, null, null, null, null, null, null)).learningProfile()).isNull();
    }

    @Test
    void emptyAnswersStayUnansweredAfterMapping() {
        LearnerProfileAnswers a = mapper.toCommand(new LearnerProfileAnswersRequest(null, null, null, null));

        assertThat(a.answered()).isFalse();
    }

    @Test
    void learnerProfileRequestKeepsConsentNullsAndCopiesTheTopicList() {
        List<String> ids = new java.util.ArrayList<>(List.of("c1"));
        SaveLearnerProfileCommand c = mapper.toCommand(new LearnerProfileRequest(LearningGoal.PERSONAL, LearnerLevel.ADVANCED, 45,
                ContentLanguage.BOTH, ids, null, true));
        ids.add("c2");

        assertThat(c.personalizationConsent()).isNull();
        assertThat(c.usageAnalyticsConsent()).isTrue();
        assertThat(c.categoryIds()).containsExactly("c1");
        assertThat(mapper.toCommand(new LearnerProfileRequest(null, null, null, null, null, null, null)).categoryIds()).isNull();
    }

    @Test
    void learnerProfileViewBecomesDto() {
        LearnerProfileDto dto = mapper.toDto(new LearnerProfileView(LearningGoal.CERTIFICATE, LearnerLevel.BEGINNER, 15,
                ContentLanguage.VI, List.of("c1"), true, false, LearnerProfileStatus.COMPLETED, t));

        assertThat(dto.goal()).isEqualTo(LearningGoal.CERTIFICATE);
        assertThat(dto.categoryIds()).containsExactly("c1");
        assertThat(dto.personalizationConsent()).isTrue();
        assertThat(dto.usageAnalyticsConsent()).isFalse();
        assertThat(dto.status()).isEqualTo(LearnerProfileStatus.COMPLETED);
        assertThat(dto.updatedAt()).isEqualTo(t);
        assertThat(mapper.toDto(new LearnerProfileView(null, null, null, null, null, false, false, LearnerProfileStatus.NONE, null)).categoryIds()).isNull();
    }

    @Test
    void instructorApplicationAndTerminationRequestsBecomeCommands() {
        assertThat(mapper.toCommand(new InstructorApplicationRequest("cv", "b".repeat(50))))
                .isEqualTo(new InstructorApplicationCommand("cv", "b".repeat(50)));
        assertThat(mapper.toCommand(new TerminatePartnershipRequest(PartnershipTerminationReasonType.FRAUD_OR_MISCONDUCT, "why")))
                .isEqualTo(new TerminatePartnershipCommand(PartnershipTerminationReasonType.FRAUD_OR_MISCONDUCT, "why"));
    }
}
