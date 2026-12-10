package com.cinx.learning.catalog.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.SaveLessonStyleCommand;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.CourseLessonStyleView;
import com.cinx.learning.catalog.application.query.LessonStyleSnapshot;
import com.cinx.learning.catalog.application.query.UserView;
import com.cinx.learning.catalog.domain.AiBuildKind;
import com.cinx.learning.catalog.domain.AiBuildStatus;
import com.cinx.learning.catalog.domain.AiLessonBuild;
import com.cinx.learning.catalog.domain.AiLessonBuildRepository;
import com.cinx.learning.catalog.domain.BrandTemplateStatus;
import com.cinx.learning.catalog.domain.CourseLessonStyle;
import com.cinx.learning.catalog.domain.CourseLessonStyleRepository;
import com.cinx.learning.catalog.domain.InstructorBrandKit;
import com.cinx.learning.catalog.domain.InstructorBrandKitRepository;
import com.cinx.learning.catalog.domain.InstructorBrandTemplate;
import com.cinx.learning.catalog.domain.InstructorBrandTemplateRepository;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.catalog.domain.LessonStyleSource;
import com.cinx.learning.shared.application.UpstreamCallException;
import com.cinx.learning.shared.domain.CourseMembershipRole;
import com.cinx.learning.shared.domain.CoursePublishStatus;
import com.cinx.learning.shared.domain.CourseStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class CourseLessonStyleServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T09:00:00Z"), ZoneOffset.UTC);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OWNER_LOGOS = "instructors/owner-1/brand/logos/";

    @Mock
    private CourseLessonStyleRepository styles;
    @Mock
    private InstructorBrandKitRepository kits;
    @Mock
    private InstructorBrandTemplateRepository templates;
    @Mock
    private AiLessonBuildRepository builds;
    @Mock
    private LessonRepository lessons;
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private ICourseAccessService courseAccess;
    @Mock
    private InstructorDirectory instructors;
    @Mock
    private ObjectStorage storage;

    private CourseLessonStyleService service;

    @BeforeEach
    void setUp() {
        service = new CourseLessonStyleService(styles, kits, templates, builds, lessons, catalogLookup, courseAccess, instructors,
                new LessonStyleChecker(), storage, JSON, CLOCK);
        lenient().doReturn(Optional.of(course(CourseStatus.DRAFT, CoursePublishStatus.REJECTED))).when(catalogLookup).course("c1");
        lenient().doAnswer(invocation -> invocation.getArgument(0)).when(styles).save(any());
        lenient().doAnswer(invocation -> "https://signed.test/" + invocation.getArgument(0)).when(storage).generatePrivateGetUrl(anyString());
        lenient().doReturn(ApiResponse.success("ok", new UserView("owner-1", "Nguyễn Văn A", "a@x.vn", null, null, null, null)))
                .when(instructors).getInstructorById("owner-1");
        lenient().doReturn(List.of()).when(builds).findAttachedByCourseId("c1");
    }

    private static CourseInfo course(CourseStatus status, CoursePublishStatus publish) {
        return CourseInfo.builder().id("c1").instructorId("owner-1").title("Java").status(status).publishStatus(publish).build();
    }

    private void role(String user, CourseMembershipRole role) {
        for (CourseMembershipRole needed : CourseMembershipRole.values()) {
            boolean ok = switch (needed) {
                case EDITOR -> role.canEdit();
                case MANAGER -> role.canSubmit();
                case OWNER -> role == CourseMembershipRole.OWNER;
            };
            lenient().doReturn(ok).when(courseAccess).hasCourseCapability(eq(user), any(CourseInfo.class), eq(needed));
        }
    }

    private static ObjectNode example(String name) throws Exception {
        return (ObjectNode) JSON.readTree(Files.readString(Path.of("..", "contracts", "lesson-style", "examples", name + ".json")));
    }

    private static InstructorBrandTemplate readyTemplate(String user) {
        return InstructorBrandTemplate.builder().id("t1").userId(user).name("School").sourceKey("instructors/" + user + "/brand/sources/s.pptx")
                .status(BrandTemplateStatus.READY).aspect(1.778)
                .layoutsJson("[{\"index\":0,\"name\":\"Title\",\"texts\":[],\"shapes\":[{\"type\":\"image\",\"box\":{\"x\":0,\"y\":0,\"w\":1,\"h\":1},"
                        + "\"imageKey\":\"instructors/" + user + "/brand/templates/t1/a.png\"}]}]")
                .mappingJson("{\"title\":0,\"bullets\":0,\"code\":0,\"compare\":0,\"takeaway\":0}").build();
    }

    private static AiLessonBuild build(String lesson, AiBuildKind kind, Integer styleVersion) {
        return AiLessonBuild.builder().courseId("c1").kind(kind).status(AiBuildStatus.ATTACHED).attachedLessonId(lesson)
                .styleVersion(styleVersion).build();
    }

    @Test
    void aCourseWithNoStyleGetsTheDefaultOfItsOwnersKit() {
        role("editor-1", CourseMembershipRole.EDITOR);
        doReturn(Optional.of(InstructorBrandKit.builder().userId("owner-1").displayName("Sao Mai Data").logoLightKey(OWNER_LOGOS + "a.png")
                .brandColor("#7C3AED").accentColor("#10B981").build())).when(kits).findByUserId("owner-1");

        CourseLessonStyleView view = service.get("editor-1", "c1");

        assertThat(view.source()).isEqualTo("DEFAULT");
        assertThat(view.version()).isZero();
        assertThat(view.templateId()).isNull();
        JsonNode style = view.style();
        assertThat(style.path("name").asText()).isEqualTo("Sao Mai Data");
        assertThat(style.path("logo").path("light").asText()).isEqualTo(OWNER_LOGOS + "a.png");
        assertThat(style.path("palette").path("brand").asText()).isEqualTo("#7C3AED");
        assertThat(style.path("palette").path("accent").asText()).isEqualTo("#10B981");
        assertThat(LessonStyleChecker.failingPairs(new java.util.LinkedHashMap<>(JSON.convertValue(style.get("palette"),
                new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, String>>() { })))).isEmpty();
        assertThat(view.assets()).containsKey(OWNER_LOGOS + "a.png");
        verify(styles, never()).save(any());
    }

    @Test
    void anOwnerWithoutAKitGetsTheCinxDefaultNamedAfterTheirProfile() {
        role("owner-1", CourseMembershipRole.OWNER);

        JsonNode style = service.get("owner-1", "c1").style();

        assertThat(style.path("name").asText()).isEqualTo("Nguyễn Văn A");
        assertThat(style.path("logo").isNull()).isTrue();
        assertThat(style.path("palette").path("brand").asText()).isEqualTo("#0F766E");
    }

    @Test
    void aProfileThatCannotBeReadFallsBackToCinx() {
        role("owner-1", CourseMembershipRole.OWNER);
        doThrow(new UpstreamCallException(false, null)).when(instructors).getInstructorById("owner-1");

        assertThat(service.get("owner-1", "c1").style().path("name").asText()).isEqualTo("Cinx");
    }

    @Test
    void aStoredStyleIsReturnedWithItsVersionAndSource() throws Exception {
        role("editor-1", CourseMembershipRole.EDITOR);
        doReturn(Optional.of(CourseLessonStyle.builder().courseId("c1").version(4).source(LessonStyleSource.COZX)
                .specJson(example("nocturne").toString()).build())).when(styles).findByCourseId("c1");

        CourseLessonStyleView view = service.get("editor-1", "c1");

        assertThat(view.version()).isEqualTo(4);
        assertThat(view.source()).isEqualTo("COZX");
        assertThat(view.style().path("name").asText()).isEqualTo("Nocturne Labs");
    }

    @Test
    void someoneOutsideTheTeamCannotTellTheCourseExists() {
        doReturn(false).when(courseAccess).hasCourseCapability(any(String.class), any(CourseInfo.class), any());

        assertThatThrownBy(() -> service.get("stranger", "c1")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.save("stranger", "c1", new SaveLessonStyleCommand("DEFAULT", null, null)))
                .isInstanceOf(NotFoundException.class);
        verify(styles, never()).save(any());
    }

    @Test
    void anEditorReadsButCannotChangeTheStyle() throws Exception {
        role("editor-1", CourseMembershipRole.EDITOR);

        assertThat(service.get("editor-1", "c1")).isNotNull();
        assertThatThrownBy(() -> service.save("editor-1", "c1", new SaveLessonStyleCommand("COZX", example("default"), null)))
                .isInstanceOf(ForbiddenException.class);
        verify(styles, never()).save(any());
    }

    @Test
    void aManagerAndTheOwnerStoreVersionOneThenTwo() throws Exception {
        role("manager-1", CourseMembershipRole.MANAGER);
        role("owner-1", CourseMembershipRole.OWNER);

        CourseLessonStyleView first = service.save("manager-1", "c1", new SaveLessonStyleCommand("COZX", example("nocturne"), null));
        doReturn(Optional.of(CourseLessonStyle.builder().courseId("c1").version(1).source(LessonStyleSource.COZX)
                .createdAt(LocalDateTime.of(2026, 11, 1, 0, 0)).specJson("{}").build())).when(styles).findByCourseIdForUpdate("c1");
        CourseLessonStyleView second = service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", example("ngan-ha"), null));

        assertThat(first.version()).isEqualTo(1);
        assertThat(second.version()).isEqualTo(2);
        ArgumentCaptor<CourseLessonStyle> saved = ArgumentCaptor.forClass(CourseLessonStyle.class);
        verify(styles, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getAllValues().get(0).getUpdatedBy()).isEqualTo("manager-1");
        assertThat(saved.getAllValues().get(1).getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 11, 1, 0, 0));
        assertThat(saved.getAllValues().get(1).getSpecJson()).contains("Ngân Hà");
    }

    @Test
    void aStyleIsCheckedAndItsColoursRaisedBeforeItIsStored() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        ObjectNode bad = example("default");
        ((ObjectNode) bad.get("palette")).put("ink", "#C0C0C0");

        service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", bad, null));

        ArgumentCaptor<CourseLessonStyle> saved = ArgumentCaptor.forClass(CourseLessonStyle.class);
        verify(styles).save(saved.capture());
        String ink = JSON.readTree(saved.getValue().getSpecJson()).path("palette").path("ink").asText();
        assertThat(LessonStyleChecker.contrast(ink, "#F4F8F7")).isGreaterThanOrEqualTo(4.5);
    }

    @Test
    void aLayoutSetAndTheIconFlagAreStoredAndReturnedUnchanged() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        ObjectNode style = example("cards-layout");
        style.set("icons", JSON.createObjectNode().put("enabled", false));

        CourseLessonStyleView view = service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", style, null));

        ArgumentCaptor<CourseLessonStyle> saved = ArgumentCaptor.forClass(CourseLessonStyle.class);
        verify(styles).save(saved.capture());
        JsonNode stored = JSON.readTree(saved.getValue().getSpecJson());
        assertThat(stored.path("layoutSet")).isEqualTo(style.path("layoutSet"));
        assertThat(stored.path("icons")).isEqualTo(style.path("icons"));
        assertThat(view.style().path("layoutSet")).isEqualTo(style.path("layoutSet"));
        assertThat(service.check(style)).isEqualTo(style);
    }

    @Test
    void aLayoutSetWithACellOutsideTheGridIsNotStored() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        ObjectNode style = example("cards-layout");
        ((ObjectNode) style.get("layoutSet").get("variants").get("title").get(0).get("regions").get(0).get("at")).put("col", 12).put("colSpan", 3);

        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", style, null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("runs past column 12");
        verify(styles, never()).save(any());
    }

    @Test
    void aStyleTheSchemaRefusesIsNotStored() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        ObjectNode bad = example("default");
        bad.put("script", "alert(1)");

        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", bad, null)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", null, null)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("RANDOM", example("default"), null)))
                .isInstanceOf(BadRequestException.class);
        verify(styles, never()).save(any());
    }

    @Test
    void aLogoOfAnotherUserIsRefused() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        ObjectNode style = example("default");
        style.putObject("logo").put("light", "instructors/someone-else/brand/logos/a.png");

        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", style, null)))
                .isInstanceOf(ForbiddenException.class);
        ((ObjectNode) style.get("logo")).put("light", OWNER_LOGOS + "../../x/a.png");
        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", style, null)))
                .isInstanceOf(ForbiddenException.class);
        verify(styles, never()).save(any());
    }

    @Test
    void aCourseUnderReviewOrArchivedIsLockedForTheStyle() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        doReturn(Optional.of(course(CourseStatus.DRAFT, CoursePublishStatus.WAITING_APPROVAL))).when(catalogLookup).course("c1");
        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("DEFAULT", null, null)))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("waiting");
        doReturn(Optional.of(course(CourseStatus.ARCHIVED, CoursePublishStatus.PUBLISHED))).when(catalogLookup).course("c1");
        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("DEFAULT", null, null)))
                .isInstanceOf(ForbiddenException.class);
        verify(styles, never()).save(any());
    }

    @Test
    void theTemplateSourceKeepsACopyOfTheOwnersReadyTemplate() throws Exception {
        role("manager-1", CourseMembershipRole.MANAGER);
        doReturn(Optional.of(readyTemplate("owner-1"))).when(templates).findById("t1");

        CourseLessonStyleView view = service.save("manager-1", "c1", new SaveLessonStyleCommand("TEMPLATE", null, "t1"));

        assertThat(view.source()).isEqualTo("TEMPLATE");
        assertThat(view.templateId()).isEqualTo("t1");
        JsonNode template = view.style().path("template");
        assertThat(template.path("templateId").asText()).isEqualTo("t1");
        assertThat(template.path("aspect").asDouble()).isEqualTo(1.778);
        assertThat(template.path("sourceKey").asText()).isEqualTo("instructors/owner-1/brand/sources/s.pptx");
        assertThat(template.path("layouts").get(0).path("index").asInt()).isZero();
        assertThat(template.path("mapping").path("code").asInt()).isZero();
        assertThat(view.assets()).containsKey("instructors/owner-1/brand/templates/t1/a.png");
    }

    @Test
    void aTemplateOfSomeoneElseOrNotYetReadyCannotBeTaken() {
        role("owner-1", CourseMembershipRole.OWNER);
        doReturn(Optional.of(readyTemplate("manager-1"))).when(templates).findById("t1");
        InstructorBrandTemplate reviewing = readyTemplate("owner-1");
        reviewing.setId("t2");
        reviewing.setStatus(BrandTemplateStatus.NEEDS_REVIEW);
        doReturn(Optional.of(reviewing)).when(templates).findById("t2");

        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("TEMPLATE", null, "t1")))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("TEMPLATE", null, "t2")))
                .isInstanceOf(ConflictException.class).hasMessage("TEMPLATE_NOT_READY");
        assertThatThrownBy(() -> service.save("owner-1", "c1", new SaveLessonStyleCommand("TEMPLATE", null, null)))
                .isInstanceOf(BadRequestException.class);
        verify(styles, never()).save(any());
    }

    @Test
    void aCozxStyleNeverCarriesATemplateCopyFromTheRequest() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        ObjectNode style = example("default");
        style.set("template", JSON.readTree("{\"templateId\":\"x\"}"));

        CourseLessonStyleView view = service.save("owner-1", "c1", new SaveLessonStyleCommand("COZX", style, null));

        assertThat(view.style().path("template").isNull()).isTrue();
    }

    @Test
    void theDefaultSourceStoresTheOwnersDefaultAsItIsNow() {
        role("owner-1", CourseMembershipRole.OWNER);
        doReturn(Optional.of(InstructorBrandKit.builder().userId("owner-1").displayName("Brand").build())).when(kits).findByUserId("owner-1");

        CourseLessonStyleView view = service.save("owner-1", "c1", new SaveLessonStyleCommand("DEFAULT", null, null));

        assertThat(view.source()).isEqualTo("DEFAULT");
        assertThat(view.version()).isEqualTo(1);
        assertThat(view.style().path("name").asText()).isEqualTo("Brand");
    }

    @Test
    void lessonsOnAnOlderStyleVersionAreListedWithTheirTitles() throws Exception {
        role("owner-1", CourseMembershipRole.OWNER);
        doReturn(Optional.of(CourseLessonStyle.builder().courseId("c1").version(3).source(LessonStyleSource.COZX)
                .specJson(example("default").toString()).build())).when(styles).findByCourseId("c1");
        // newest first: lesson-1 has a current video and an old reading PDF, lesson-2 a current one, lesson-3 one from before styles
        doReturn(List.of(build("lesson-1", AiBuildKind.VIDEO, 3), build("lesson-1", AiBuildKind.READING_PDF, 2),
                build("lesson-1", AiBuildKind.VIDEO, 1), build("lesson-2", AiBuildKind.VIDEO, 3), build("lesson-3", AiBuildKind.SLIDES, null)))
                .when(builds).findAttachedByCourseId("c1");
        doReturn(List.of(Lesson.builder().stableId("lesson-1").title("Vòng lặp").build())).when(lessons).findByCourseAndStableId("c1", "lesson-1");
        doReturn(List.of(Lesson.builder().stableId("lesson-3").title("Mảng").build())).when(lessons).findByCourseAndStableId("c1", "lesson-3");

        List<CourseLessonStyleView.OutdatedLesson> outdated = service.get("owner-1", "c1").outdatedLessons();

        assertThat(outdated).extracting(CourseLessonStyleView.OutdatedLesson::lessonId).containsExactly("lesson-1", "lesson-3");
        assertThat(outdated).extracting(CourseLessonStyleView.OutdatedLesson::title).containsExactly("Vòng lặp", "Mảng");
    }

    @Test
    void aBuildFromBeforeStylesIsCurrentWhileTheCourseHasNoStoredStyle() {
        role("owner-1", CourseMembershipRole.OWNER);
        doReturn(List.of(build("lesson-3", AiBuildKind.SLIDES, null))).when(builds).findAttachedByCourseId("c1");

        assertThat(service.get("owner-1", "c1").outdatedLessons()).isEmpty();
    }

    @Test
    void theCheckReturnsTheStyleWithItsColoursAdjustedAndStoresNothing() throws Exception {
        ObjectNode bad = example("default");
        ((ObjectNode) bad.get("palette")).put("muted", "#DDDDDD");

        JsonNode checked = service.check(bad);

        assertThat(checked.path("palette").path("muted").asText()).isNotEqualTo("#DDDDDD");
        verify(styles, never()).save(any());
    }

    @Test
    void aBuildStartsFromTheStoredStyleOrTheDefaultAtVersionZero() throws Exception {
        doReturn(Optional.of(CourseLessonStyle.builder().courseId("c1").version(5).source(LessonStyleSource.COZX)
                .specJson(example("xuong-moc").toString()).build())).when(styles).findByCourseId("c1");

        LessonStyleSnapshot stored = service.snapshot("c1");

        assertThat(stored.version()).isEqualTo(5);
        assertThat(stored.spec().path("name").asText()).isEqualTo("Xưởng Mộc");
        doReturn(Optional.empty()).when(styles).findByCourseId("c1");
        LessonStyleSnapshot derived = service.snapshot("c1");
        assertThat(derived.version()).isZero();
        assertThat(derived.spec().path("version").asInt()).isEqualTo(1);
    }
}
