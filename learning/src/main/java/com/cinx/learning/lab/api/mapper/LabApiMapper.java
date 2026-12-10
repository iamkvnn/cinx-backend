package com.cinx.learning.lab.api.mapper;

import com.cinx.learning.lab.api.dto.request.CreateLabRequest;
import com.cinx.learning.lab.api.dto.request.LabAttemptRequest;
import com.cinx.learning.lab.api.dto.request.LabSignatureRequest;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.dto.response.LabAttemptResponse;
import com.cinx.learning.lab.api.dto.response.LabAttemptSummaryResponse;
import com.cinx.learning.lab.api.dto.response.LabAuthoringResponse;
import com.cinx.learning.lab.api.dto.response.LabBundleResponse;
import com.cinx.learning.lab.api.dto.response.LabLearnerResponse;
import com.cinx.learning.lab.api.dto.response.LabCheckResponse;
import com.cinx.learning.lab.api.dto.response.LabDraftResponse;
import com.cinx.learning.lab.api.dto.response.LabReleaseResponse;
import com.cinx.learning.lab.api.dto.response.LabRuntimeResponse;
import com.cinx.learning.lab.api.dto.response.LabSignatureResponse;
import com.cinx.learning.lab.application.command.CreateLabCommand;
import com.cinx.learning.lab.application.command.StartLabAttemptCommand;
import com.cinx.learning.lab.application.command.SaveLabDraftCommand;
import com.cinx.learning.lab.application.query.LabAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabAttemptView;
import com.cinx.learning.lab.application.query.LabAuthoringView;
import com.cinx.learning.lab.application.query.LabLearnerView;
import com.cinx.learning.lab.application.query.LabCheckView;
import com.cinx.learning.lab.application.query.LabDraftView;
import com.cinx.learning.lab.application.query.LabReleaseView;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.application.query.LabRuntimeView;
import com.cinx.learning.lab.domain.LabSignature;
import com.cinx.learning.lab.api.dto.response.LabProjectAttemptResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectAttemptSummaryResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectAuthoringResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectDraftResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectValidationResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectViewResponse;
import com.cinx.learning.lab.api.dto.response.LabStackResponse;
import com.cinx.learning.lab.application.command.SaveLabProjectCommand;
import com.cinx.learning.lab.application.query.LabProjectAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabProjectAttemptView;
import com.cinx.learning.lab.application.query.LabProjectAuthoringView;
import com.cinx.learning.lab.application.query.LabProjectDraftView;
import com.cinx.learning.lab.application.query.LabProjectLearnerView;
import com.cinx.learning.lab.application.query.LabProjectValidationView;
import com.cinx.learning.lab.application.query.LabStackView;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentAttemptResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentAttemptSummaryResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentAuthoringResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentDraftResponse;
import com.cinx.learning.lab.api.dto.response.LabTutorContextResponse;
import com.cinx.learning.lab.api.dto.request.LabRecipeRequest;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentCatalogResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentImageResponse;
import com.cinx.learning.lab.api.dto.response.LabRecipeResponse;
import com.cinx.learning.lab.api.dto.response.LabReviewResponse;
import com.cinx.learning.lab.application.query.LabEnvironmentCatalogView;
import com.cinx.learning.lab.application.query.LabReviewView;
import com.cinx.learning.lab.application.query.LabTutorContextView;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentValidationResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentViewResponse;
import com.cinx.learning.lab.api.dto.response.LabSessionResponse;
import com.cinx.learning.lab.api.dto.response.LabSessionTicketResponse;
import com.cinx.learning.lab.application.command.SaveLabEnvironmentCommand;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptView;
import com.cinx.learning.lab.application.query.LabEnvironmentAuthoringView;
import com.cinx.learning.lab.application.query.LabEnvironmentDraftView;
import com.cinx.learning.lab.application.query.LabEnvironmentImageView;
import com.cinx.learning.lab.application.query.LabEnvironmentLearnerView;
import com.cinx.learning.lab.application.query.LabEnvironmentValidationView;
import com.cinx.learning.lab.application.query.LabSessionTicketView;
import com.cinx.learning.lab.application.query.LabSessionView;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface LabApiMapper {
    CreateLabCommand toCommand(CreateLabRequest request);

    SaveLabDraftCommand toCommand(SaveLabDraftRequest request);

    SaveLabDraftCommand.Language toCommand(SaveLabDraftRequest.Language language);

    SaveLabDraftCommand.TestCase toCommand(SaveLabDraftRequest.TestCase testCase);

    LabSignature toSignature(LabSignatureRequest signature);

    LabSignature.Param toParam(LabSignatureRequest.Param param);

    LabDraftResponse toResponse(LabDraftView view);

    LabDraftResponse.Language toResponse(LabDraftView.Language language);

    LabDraftResponse.TestCase toResponse(LabDraftView.TestCase testCase);

    LabSignatureResponse toResponse(LabSignature signature);

    LabSignatureResponse.Param toResponse(LabSignature.Param param);

    LabRuntimeResponse toResponse(LabRuntimeView runtime);

    LabAuthoringResponse toResponse(LabAuthoringView view);

    LabCheckResponse toResponse(LabCheckView view);

    LabCheckResponse.Issue toResponse(LabCheck.Issue issue);

    LabCheckResponse.Language toResponse(LabCheck.Language language);

    LabCheckResponse.Result toResponse(LabCheck.Result result);

    LabCheckResponse.Failure toResponse(LabCheck.Failure failure);

    LabReleaseResponse toResponse(LabReleaseView view);

    StartLabAttemptCommand toCommand(LabAttemptRequest request);

    LabLearnerResponse toResponse(LabLearnerView view);

    LabLearnerResponse.Language toResponse(LabLearnerView.Language language);

    LabLearnerResponse.VisibleCase toResponse(LabLearnerView.VisibleCase visibleCase);

    LabAttemptResponse toResponse(LabAttemptView view);

    LabAttemptResponse.CaseResult toResponse(LabAttemptView.CaseResult result);

    LabAttemptSummaryResponse toResponse(LabAttemptSummaryView view);

    LabBundleResponse toResponse(LabRunnerBundle bundle);

    LabBundleResponse.Language toResponse(LabRunnerBundle.Language language);

    LabBundleResponse.TestCase toResponse(LabRunnerBundle.TestCase testCase);

    LabBundleResponse.ProjectFile toResponse(LabRunnerBundle.ProjectFile file);

    SaveLabProjectCommand toProjectCommand(SaveLabDraftRequest request);

    SaveLabProjectCommand.File toProjectCommand(SaveLabDraftRequest.File file);

    LabStackResponse toResponse(LabStackView view);

    LabProjectDraftResponse toResponse(LabProjectDraftView view);

    LabProjectDraftResponse.File toResponse(LabProjectDraftView.File file);

    LabProjectAuthoringResponse toResponse(LabProjectAuthoringView view);

    LabProjectValidationResponse toResponse(LabProjectValidationView view);

    LabProjectValidationResponse.Test toResponse(LabProjectValidationView.Test test);

    LabProjectValidationResponse.Issue toResponse(LabProjectValidationView.Issue issue);

    LabProjectViewResponse toResponse(LabProjectLearnerView view);

    LabProjectViewResponse.Stack toResponse(LabProjectLearnerView.Stack stack);

    LabProjectViewResponse.File toResponse(LabProjectLearnerView.File file);

    LabProjectViewResponse.TestRef toResponse(LabProjectLearnerView.TestRef ref);

    LabProjectViewResponse.OwnFiles toResponse(LabProjectLearnerView.OwnFiles own);

    LabProjectAttemptResponse toResponse(LabProjectAttemptView view);

    LabProjectAttemptResponse.Test toResponse(LabProjectAttemptView.Test test);

    LabProjectAttemptSummaryResponse toResponse(LabProjectAttemptSummaryView view);

    LabBundleResponse.Environment toResponse(LabRunnerBundle.Environment environment);

    LabBundleResponse.Step toResponse(LabRunnerBundle.Step step);

    SaveLabEnvironmentCommand toEnvironmentCommand(SaveLabDraftRequest request);

    SaveLabEnvironmentCommand.Step toEnvironmentCommand(SaveLabDraftRequest.Step step);

    LabEnvironmentImageResponse toResponse(LabEnvironmentImageView view);

    LabEnvironmentCatalogResponse toResponse(LabEnvironmentCatalogView view);

    LabEnvironmentCatalogResponse.Recipe toResponse(LabEnvironmentCatalogView.Recipe recipe);

    LabEnvironmentCatalogResponse.Service toResponse(LabEnvironmentCatalogView.Service service);

    LabEnvironmentCatalogResponse.Limits toResponse(LabEnvironmentCatalogView.Limits limits);

    LabRecipeResponse toResponse(LabRecipe recipe);

    LabRecipeResponse.Service toResponse(LabRecipe.Service service);

    LabRecipeResponse.App toResponse(LabRecipe.App app);

    LabRecipeResponse.File toResponse(LabRecipe.File file);

    /** A recipe left out of a save stays null, so the stored one is kept; a service's {@code learnerEditable} defaults to true */
    default LabRecipe toRecipe(LabRecipeRequest recipe) {
        if (recipe == null) {
            return null;
        }
        return new LabRecipe(recipe.packages(),
                recipe.services() == null ? null : recipe.services().stream()
                        .map(s -> new LabRecipe.Service(s.id(), s.learnerEditable() == null || s.learnerEditable(), s.boot() == null || s.boot(),
                                s.learnerRestarts() == null || s.learnerRestarts())).toList(),
                recipe.files() == null ? null : recipe.files().stream().map(f -> new LabRecipe.File(f.path(), f.content(), f.executable())).toList(),
                recipe.learnerScript(),
                recipe.app() == null || recipe.app().command() == null || recipe.app().command().isBlank() ? null
                        : new LabRecipe.App(recipe.app().command(), recipe.app().dir(), recipe.app().port()));
    }

    LabEnvironmentViewResponse.Service toResponse(LabEnvironmentLearnerView.Service service);

    LabEnvironmentViewResponse.PreviewPort toViewPort(LabPreviewPort port);

    LabTutorContextResponse toResponse(LabTutorContextView view);

    LabTutorContextResponse.Attempt toResponse(LabTutorContextView.Attempt attempt);

    LabTutorContextResponse.Failure toResponse(LabTutorContextView.Failure failure);

    LabEnvironmentDraftResponse.PreviewPort toDraftPort(LabPreviewPort port);

    /** A port left blank becomes 0, which the validator refuses with the row's position */
    default LabPreviewPort toPreviewPort(SaveLabDraftRequest.PreviewPort port) {
        return port == null ? null : new LabPreviewPort(port.port() == null ? 0 : port.port(), port.label());
    }

    default LabReviewResponse toResponse(LabReviewView view) {
        LabReviewView.Detail d = view.detail();
        return new LabReviewResponse(view.releaseId(), view.version(), view.courseId(), view.courseTitle(), view.lessonId(), view.lessonTitle(),
                view.instructorId(), view.instructorName(), view.imageId(), view.submittedAt(), view.reviewStatus(), view.reviewedAt(),
                view.reviewerId(), view.reviewReason(), d == null ? null : d.statement(), d == null ? null : d.setupScript(),
                d == null ? null : toResponse(d.recipe()),
                d == null ? null : d.steps().stream().map(s -> new LabReviewResponse.Step(s.id(), s.title(), s.body(), s.checkScript(), s.solveScript())).toList(),
                d == null ? null : d.previousReleaseId());
    }

    LabEnvironmentViewResponse toResponse(LabEnvironmentLearnerView view);

    LabEnvironmentViewResponse.Step toResponse(LabEnvironmentLearnerView.Step step);

    LabEnvironmentAttemptResponse toResponse(LabEnvironmentAttemptView view);

    LabEnvironmentAttemptResponse.Step toResponse(LabEnvironmentAttemptView.StepResult step);

    LabEnvironmentAttemptSummaryResponse toResponse(LabEnvironmentAttemptSummaryView view);

    LabEnvironmentDraftResponse toResponse(LabEnvironmentDraftView view);

    LabEnvironmentDraftResponse.Step toResponse(LabEnvironmentDraftView.Step step);

    LabEnvironmentValidationResponse toResponse(LabEnvironmentValidationView view);

    LabEnvironmentValidationResponse.Setup toResponse(LabEnvironmentValidationView.Setup setup);

    LabEnvironmentValidationResponse.Step toResponse(LabEnvironmentValidationView.Step step);

    LabEnvironmentValidationResponse.Issue toResponse(LabEnvironmentValidationView.Issue issue);

    LabEnvironmentAuthoringResponse toResponse(LabEnvironmentAuthoringView view);

    LabSessionResponse toResponse(LabSessionView view);

    LabSessionTicketResponse toResponse(LabSessionTicketView view);
}
