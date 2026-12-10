package com.cinx.learning.catalog.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.BrandTemplateImportedCommand;
import com.cinx.learning.catalog.application.command.CreateBrandKitUploadCommand;
import com.cinx.learning.catalog.application.command.ImportBrandTemplateCommand;
import com.cinx.learning.catalog.application.command.SaveBrandKitCommand;
import com.cinx.learning.catalog.application.command.SaveTemplateMappingCommand;
import com.cinx.learning.catalog.application.event.BrandTemplateImportRequestedEvent;
import com.cinx.learning.catalog.application.query.BrandKitView;
import com.cinx.learning.catalog.application.query.BrandTemplateView;
import com.cinx.learning.catalog.domain.BrandTemplateStatus;
import com.cinx.learning.catalog.domain.CourseLessonStyleRepository;
import com.cinx.learning.catalog.domain.InstructorBrandKit;
import com.cinx.learning.catalog.domain.InstructorBrandKitRepository;
import com.cinx.learning.catalog.domain.InstructorBrandTemplate;
import com.cinx.learning.catalog.domain.InstructorBrandTemplateRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class BrandKitServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T09:00:00Z"), ZoneOffset.UTC);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LOGOS = "instructors/u1/brand/logos/";
    private static final String SOURCES = "instructors/u1/brand/sources/";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0};
    private static final String LAYOUTS = """
            [{"index":0,"name":"Title","texts":[],"shapes":[{"type":"image","box":{"x":0,"y":0,"w":1,"h":1},"imageKey":"instructors/u1/brand/templates/t1/a.png"}]},
             {"index":3,"name":"Body","texts":[],"shapes":[]}]""";

    @Mock
    private InstructorBrandKitRepository kits;
    @Mock
    private InstructorBrandTemplateRepository templates;
    @Mock
    private CourseLessonStyleRepository styles;
    @Mock
    private ObjectStorage storage;
    @Mock
    private CourseEvents events;

    private BrandKitService service;

    @BeforeEach
    void setUp() {
        service = new BrandKitService(kits, templates, styles, storage, events, JSON, CLOCK);
        lenient().doAnswer(invocation -> invocation.getArgument(0)).when(kits).save(any());
        lenient().doAnswer(invocation -> invocation.getArgument(0)).when(templates).save(any());
        lenient().doAnswer(invocation -> "https://signed.test/" + invocation.getArgument(0)).when(storage).generatePrivateGetUrl(anyString());
    }

    private static SaveBrandKitCommand kit(String light, String dark, String brand, String accent) {
        return new SaveBrandKitCommand("Sao Mai Data", light, dark, brand, accent);
    }

    private static InstructorBrandTemplate template(String id, String user, BrandTemplateStatus status) {
        return InstructorBrandTemplate.builder().id(id).userId(user).name("School").sourceKey(SOURCES + id + ".pptx").status(status)
                .aspect(1.778).layoutsJson(LAYOUTS).mappingJson("{\"title\":0,\"bullets\":3,\"code\":3,\"compare\":3,\"takeaway\":0}")
                .createdAt(LocalDateTime.of(2026, 11, 29, 9, 0)).updatedAt(LocalDateTime.of(2026, 11, 29, 9, 0)).build();
    }

    private static SaveTemplateMappingCommand mapping(int title, int bullets) {
        return new SaveTemplateMappingCommand(new LessonStyleSpec.Mapping(title, bullets, bullets, bullets, title));
    }

    @Test
    void aLogoUploadIsSignedPrivatelyUnderTheCallersOwnPrefix() {
        doReturn("https://put.test/a").when(storage).generatePrivatePresignedUrl(anyString(), anyString());

        var upload = service.createUpload("u1", new CreateBrandKitUploadCommand("LOGO", "image/png", 1000));

        assertThat(upload.fileKey()).startsWith(LOGOS).endsWith(".png");
        assertThat(upload.uploadUrl()).isEqualTo("https://put.test/a");
        verify(storage).generatePrivatePresignedUrl(upload.fileKey(), "image/png");
    }

    @Test
    void uploadsAreLimitedByTypeAndSize() {
        assertThatThrownBy(() -> service.createUpload("u1", new CreateBrandKitUploadCommand("LOGO", "image/svg+xml", 10)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.createUpload("u1", new CreateBrandKitUploadCommand("LOGO", "image/png", 2L * 1024 * 1024 + 1)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.createUpload("u1", new CreateBrandKitUploadCommand("TEMPLATE", "application/pdf", 10)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.createUpload("u1", new CreateBrandKitUploadCommand("TEMPLATE", BrandKitService.PPTX, 50L * 1024 * 1024 + 1)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.createUpload("u1", new CreateBrandKitUploadCommand("VOICE", "audio/wav", 10)))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void aTemplateUploadKeepsItsExtension() {
        doReturn("https://put.test/t").when(storage).generatePrivatePresignedUrl(anyString(), anyString());

        assertThat(service.createUpload("u1", new CreateBrandKitUploadCommand("TEMPLATE", BrandKitService.POTX, 100)).fileKey())
                .startsWith(SOURCES).endsWith(".potx");
    }

    @Test
    void aPngAndAJpegAreStoredAndTheKitIsAnswered() {
        doReturn(Optional.of(PNG)).when(storage).readObject(LOGOS + "a.png");
        doReturn(Optional.of(JPEG)).when(storage).readObject(LOGOS + "b.jpg");

        BrandKitView view = service.save("u1", kit(LOGOS + "a.png", LOGOS + "b.jpg", "#0f766e", "#f59e0b"));

        ArgumentCaptor<InstructorBrandKit> saved = ArgumentCaptor.forClass(InstructorBrandKit.class);
        verify(kits).save(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo("u1");
        assertThat(saved.getValue().getBrandColor()).isEqualTo("#0F766E");
        assertThat(view.logoLightKey()).isEqualTo(LOGOS + "a.png");
        assertThat(view.assets()).containsEntry(LOGOS + "a.png", "https://signed.test/" + LOGOS + "a.png")
                .containsKey(LOGOS + "b.jpg");
    }

    @Test
    void aKeyOutsideTheCallersPrefixIsRefusedBeforeTheStoreIsTouched() {
        assertThatThrownBy(() -> service.save("u1", kit("instructors/u2/brand/logos/a.png", null, null, null)))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.save("u1", kit(LOGOS + "../../u2/a.png", null, null, null)))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.save("u1", kit(LOGOS + "a.svg", null, null, null))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.save("u1", kit("instructors/u1/voice/a.png", null, null, null))).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(storage);
        verify(kits, never()).save(any());
    }

    @Test
    void aFileThatIsNotAPngOrJpegByItsFirstBytesIsRefusedWhateverItsName() {
        doReturn(Optional.of("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes())).when(storage).readObject(LOGOS + "a.png");

        assertThatThrownBy(() -> service.save("u1", kit(LOGOS + "a.png", null, null, null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("LOGO_NOT_IMAGE");
        verify(kits, never()).save(any());
    }

    @Test
    void aLogoThatWasNeverUploadedOrIsTooBigIsRefused() {
        doReturn(Optional.empty()).when(storage).readObject(LOGOS + "missing.png");
        byte[] big = new byte[(int) BrandKitService.MAX_LOGO_BYTES + 1];
        System.arraycopy(PNG, 0, big, 0, PNG.length);
        doReturn(Optional.of(big)).when(storage).readObject(LOGOS + "big.png");

        assertThatThrownBy(() -> service.save("u1", kit(LOGOS + "missing.png", null, null, null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("LOGO_NOT_UPLOADED");
        assertThatThrownBy(() -> service.save("u1", kit(LOGOS + "big.png", null, null, null))).isInstanceOf(BadRequestException.class);
    }

    @Test
    void aLogoAlreadyStoredIsNotReadAgain() {
        doReturn(Optional.of(InstructorBrandKit.builder().userId("u1").logoLightKey(LOGOS + "a.png").version(2L).build()))
                .when(kits).findByUserId("u1");

        service.save("u1", kit(LOGOS + "a.png", null, "#0F766E", null));

        verify(storage, never()).readObject(anyString());
    }

    @Test
    void theBrandColourIsRaisedSoWhiteTextReadsOnItAndABadColourIsRefused() {
        BrandKitView view = service.save("u1", kit(null, null, "#FFE08A", "#F59E0B"));

        assertThat(LessonStyleChecker.contrast("#FFFFFF", view.brandColor())).isGreaterThanOrEqualTo(3.0);
        assertThat(view.accentColor()).isEqualTo("#F59E0B");
        assertThatThrownBy(() -> service.save("u1", kit(null, null, "teal", null))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.save("u1", new SaveBrandKitCommand("x".repeat(61), null, null, null, null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void aKitThatDoesNotExistYetIsAnEmptyKitWithItsTemplates() {
        doReturn(List.of(template("t1", "u1", BrandTemplateStatus.NEEDS_REVIEW))).when(templates).findByUserId("u1");

        BrandKitView view = service.get("u1");

        assertThat(view.displayName()).isNull();
        assertThat(view.templates()).hasSize(1);
        assertThat(view.templates().get(0).status()).isEqualTo("NEEDS_REVIEW");
        assertThat(view.templates().get(0).layouts().size()).isEqualTo(2);
        assertThat(view.assets()).containsKey("instructors/u1/brand/templates/t1/a.png");
    }

    @Test
    void aTemplateIsStoredAsReadingAndTheImportIsQueued() {
        doReturn(2L).when(templates).countByUserId("u1");

        BrandTemplateView view = service.importTemplate("u1", new ImportBrandTemplateCommand(" Trường ", SOURCES + "s.pptx"));

        assertThat(view.status()).isEqualTo("READING");
        assertThat(view.name()).isEqualTo("Trường");
        ArgumentCaptor<BrandTemplateImportRequestedEvent> event = ArgumentCaptor.forClass(BrandTemplateImportRequestedEvent.class);
        verify(events).publishBrandTemplateImportRequested(event.capture());
        assertThat(event.getValue().templateId()).isEqualTo(view.id());
        assertThat(event.getValue().ownerId()).isEqualTo("u1");
        assertThat(event.getValue().sourceKey()).isEqualTo(SOURCES + "s.pptx");
        assertThat(event.getValue().outputPrefix()).isEqualTo("instructors/u1/brand/templates/" + view.id() + "/");
    }

    @Test
    void aFourthTemplateIsRefusedAndNothingIsQueued() {
        doReturn(3L).when(templates).countByUserId("u1");

        assertThatThrownBy(() -> service.importTemplate("u1", new ImportBrandTemplateCommand("Four", SOURCES + "s.pptx")))
                .isInstanceOf(ConflictException.class).hasMessage("TEMPLATE_LIMIT");
        verifyNoInteractions(events);
        verify(templates, never()).save(any());
    }

    @Test
    void aTemplateFileOutsideTheCallersSourcePrefixOrOfAnotherTypeIsRefused() {
        assertThatThrownBy(() -> service.importTemplate("u1", new ImportBrandTemplateCommand("T", "instructors/u2/brand/sources/s.pptx")))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.importTemplate("u1", new ImportBrandTemplateCommand("T", LOGOS + "a.png")))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.importTemplate("u1", new ImportBrandTemplateCommand("T", SOURCES + "s.zip")))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.importTemplate("u1", new ImportBrandTemplateCommand(" ", SOURCES + "s.pptx")))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(events);
    }

    @Test
    void aMappingNamingALayoutTheTemplateLacksIsRefusedAndAValidOneMakesItReady() {
        doReturn(Optional.of(template("t1", "u1", BrandTemplateStatus.NEEDS_REVIEW))).when(templates).findById("t1");

        assertThatThrownBy(() -> service.saveMapping("u1", "t1", mapping(0, 7))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.saveMapping("u1", "t1", new SaveTemplateMappingCommand(
                new LessonStyleSpec.Mapping(0, 3, null, 3, 3)))).isInstanceOf(BadRequestException.class);

        BrandTemplateView view = service.saveMapping("u1", "t1", mapping(0, 3));

        assertThat(view.status()).isEqualTo("READY");
        assertThat(view.mapping().path("bullets").asInt()).isEqualTo(3);
    }

    @Test
    void aTemplateStillBeingReadOrFailedHasNoMappingToReview() {
        doReturn(Optional.of(template("t1", "u1", BrandTemplateStatus.READING))).when(templates).findById("t1");
        doReturn(Optional.of(template("t2", "u1", BrandTemplateStatus.FAILED))).when(templates).findById("t2");

        assertThatThrownBy(() -> service.saveMapping("u1", "t1", mapping(0, 0))).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.saveMapping("u1", "t2", mapping(0, 0))).isInstanceOf(ConflictException.class);
    }

    @Test
    void anotherUsersTemplateIsNotFoundForMappingAndDelete() {
        doReturn(Optional.of(template("t9", "u2", BrandTemplateStatus.READY))).when(templates).findById("t9");

        assertThatThrownBy(() -> service.saveMapping("u1", "t9", mapping(0, 3))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.deleteTemplate("u1", "t9")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.deleteTemplate("u1", "missing")).isInstanceOf(NotFoundException.class);
        verify(templates, never()).deleteById(anyString());
        verify(storage, never()).deleteObjects(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void deletingATemplateRemovesTheRowAndItsObjects() {
        doReturn(Optional.of(template("t1", "u1", BrandTemplateStatus.READY))).when(templates).findById("t1");

        service.deleteTemplate("u1", "t1");

        verify(templates).deleteById("t1");
        ArgumentCaptor<Collection<String>> keys = ArgumentCaptor.forClass(Collection.class);
        verify(storage).deleteObjects(keys.capture());
        assertThat(keys.getValue()).containsExactlyInAnyOrder(SOURCES + "t1.pptx", "instructors/u1/brand/templates/t1/a.png");
    }

    @Test
    void aCourseThatTookTheTemplateKeepsItsFilesWhenTheTemplateIsDeleted() {
        doReturn(Optional.of(template("t1", "u1", BrandTemplateStatus.READY))).when(templates).findById("t1");
        doReturn(true).when(styles).existsByTemplateId("t1");

        service.deleteTemplate("u1", "t1");

        verify(templates).deleteById("t1");
        verify(storage, never()).deleteObjects(any());
    }

    @Test
    void aReadTemplateWaitsForReview() throws Exception {
        InstructorBrandTemplate reading = template("t1", "u1", BrandTemplateStatus.READING);
        reading.setLayoutsJson(null);
        reading.setMappingJson(null);
        doReturn(Optional.of(reading)).when(templates).findById("t1");

        service.templateImported(new BrandTemplateImportedCommand("t1", 1.778, JSON.readTree(LAYOUTS),
                JSON.readTree("{\"title\":0,\"bullets\":3,\"code\":3,\"compare\":3,\"takeaway\":0}"), JSON.readTree("{\"colors\":[\"#112233\"]}"),
                JSON.readTree("[{\"from\":\"Calibri\",\"to\":\"noto-sans\"}]"), JSON.readTree("[\"EFFECTS_DROPPED\"]")));

        ArgumentCaptor<InstructorBrandTemplate> saved = ArgumentCaptor.forClass(InstructorBrandTemplate.class);
        verify(templates).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(BrandTemplateStatus.NEEDS_REVIEW);
        assertThat(saved.getValue().getAspect()).isEqualTo(1.778);
        JsonNode layouts = JSON.readTree(saved.getValue().getLayoutsJson());
        assertThat(layouts.get(1).path("index").asInt()).isEqualTo(3);
        assertThat(saved.getValue().getWarningsJson()).contains("EFFECTS_DROPPED");
        assertThat(saved.getValue().getReplacedFontsJson()).contains("noto-sans");
    }

    @Test
    void aResultForATemplateNoLongerReadingChangesNothing() throws Exception {
        doReturn(Optional.of(template("t1", "u1", BrandTemplateStatus.READY))).when(templates).findById("t1");

        service.templateImported(new BrandTemplateImportedCommand("t1", 1.0, JSON.readTree("[]"), null, null, null, null));
        service.templateImportFailed("t1", "MACROS");

        verify(templates, never()).save(any());
    }

    @Test
    void aResultForADeletedTemplateDropsTheImagesTheWorkerWrote() throws Exception {
        doReturn(Optional.empty()).when(templates).findById("t1");

        service.templateImported(new BrandTemplateImportedCommand("t1", 1.0, JSON.readTree(LAYOUTS), null, null, null, null));

        verify(storage).deleteObjects(List.of("instructors/u1/brand/templates/t1/a.png"));
        verify(templates, never()).save(any());
    }

    @Test
    void aFailedImportKeepsTheWorkersCode() {
        doReturn(Optional.of(template("t1", "u1", BrandTemplateStatus.READING))).when(templates).findById("t1");

        service.templateImportFailed("t1", "MACROS");

        ArgumentCaptor<InstructorBrandTemplate> saved = ArgumentCaptor.forClass(InstructorBrandTemplate.class);
        verify(templates).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(BrandTemplateStatus.FAILED);
        assertThat(saved.getValue().getFailureCode()).isEqualTo("MACROS");
    }
}
