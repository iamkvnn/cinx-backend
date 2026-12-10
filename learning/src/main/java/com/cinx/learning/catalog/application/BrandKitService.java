package com.cinx.learning.catalog.application;

import com.cinx.learning.shared.application.Text;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.BrandTemplateImportedCommand;
import com.cinx.learning.catalog.application.command.CreateBrandKitUploadCommand;
import com.cinx.learning.catalog.application.command.ImportBrandTemplateCommand;
import com.cinx.learning.catalog.application.command.SaveBrandKitCommand;
import com.cinx.learning.catalog.application.command.SaveTemplateMappingCommand;
import com.cinx.learning.catalog.application.event.BrandTemplateImportRequestedEvent;
import com.cinx.learning.catalog.application.query.BrandKitUploadView;
import com.cinx.learning.catalog.application.query.BrandKitView;
import com.cinx.learning.catalog.application.query.BrandTemplateView;
import com.cinx.learning.catalog.domain.BrandTemplateStatus;
import com.cinx.learning.catalog.domain.CourseLessonStyleRepository;
import com.cinx.learning.catalog.domain.InstructorBrandKit;
import com.cinx.learning.catalog.domain.InstructorBrandKitRepository;
import com.cinx.learning.catalog.domain.InstructorBrandTemplate;
import com.cinx.learning.catalog.domain.InstructorBrandTemplateRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * An instructor's brand kit: the logo, two colours and up to three PowerPoint templates. The kit is private to its owner
 * (BR-AIS-01). A template is read by the render worker, never here: the request only records it and asks for the import.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BrandKitService implements IBrandKitService {
    static final int MAX_TEMPLATES = 3;
    static final long MAX_LOGO_BYTES = 2L * 1024 * 1024;
    static final long MAX_TEMPLATE_BYTES = 50L * 1024 * 1024;
    static final String PNG = "image/png";
    static final String JPEG = "image/jpeg";
    static final String PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    static final String POTX = "application/vnd.openxmlformats-officedocument.presentationml.template";
    private static final int MAX_NAME = 60;
    private static final int MAX_TEMPLATE_NAME = 100;
    private static final Pattern HEX = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final List<String> KINDS = List.of("title", "bullets", "code", "compare", "takeaway");

    private final InstructorBrandKitRepository kits;
    private final InstructorBrandTemplateRepository templates;
    private final CourseLessonStyleRepository styles;
    private final ObjectStorage storage;
    private final CourseEvents events;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public BrandKitView get(String currentUserId) {
        return view(kits.findByUserId(currentUserId).orElse(null), currentUserId);
    }

    @Override
    public BrandKitUploadView createUpload(String currentUserId, CreateBrandKitUploadCommand command) {
        String purpose = command == null || command.purpose() == null ? "" : command.purpose();
        String type = command == null ? null : command.contentType();
        long size = command == null ? 0 : command.sizeBytes();
        String fileKey;
        switch (purpose) {
            case "LOGO" -> {
                if (!PNG.equals(type) && !JPEG.equals(type)) {
                    throw new BadRequestException(ErrorCode.BAD_REQUEST, "A logo must be a PNG or JPEG image");
                }
                requireSize(size, MAX_LOGO_BYTES, "A logo must be at most 2 MB");
                fileKey = logoPrefix(currentUserId) + UUID.randomUUID() + (PNG.equals(type) ? ".png" : ".jpg");
            }
            case "TEMPLATE" -> {
                if (!PPTX.equals(type) && !POTX.equals(type)) {
                    throw new BadRequestException(ErrorCode.BAD_REQUEST, "A template must be a .pptx or .potx file");
                }
                requireSize(size, MAX_TEMPLATE_BYTES, "A template must be at most 50 MB");
                fileKey = sourcePrefix(currentUserId) + UUID.randomUUID() + (PPTX.equals(type) ? ".pptx" : ".potx");
            }
            default -> throw new BadRequestException(ErrorCode.BAD_REQUEST, "purpose must be LOGO or TEMPLATE");
        }
        // private on purpose: the bucket's public-read ACL would make the brand files public
        return new BrandKitUploadView(storage.generatePrivatePresignedUrl(fileKey, type), fileKey);
    }

    @Override
    @Transactional
    public BrandKitView save(String currentUserId, SaveBrandKitCommand command) {
        Optional<InstructorBrandKit> previous = kits.findByUserId(currentUserId);
        String lightKey = Text.blankToNull(command.logoLightKey());
        String darkKey = Text.blankToNull(command.logoDarkKey());
        checkLogoKey(currentUserId, lightKey, previous.map(InstructorBrandKit::getLogoLightKey).orElse(null));
        checkLogoKey(currentUserId, darkKey, previous.map(InstructorBrandKit::getLogoDarkKey).orElse(null));
        String name = Text.blankToNull(command.displayName());
        if (name != null && name.trim().length() > MAX_NAME) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "displayName must be at most " + MAX_NAME + " characters");
        }
        String brand = color("brandColor", command.brandColor());
        // BR-AIS-07: white text sits on the brand colour, so it is raised until that reads
        brand = brand == null ? null : LessonStyleChecker.adjustBrandColor(brand);
        String accent = color("accentColor", command.accentColor());

        LocalDateTime now = LocalDateTime.now(clock);
        InstructorBrandKit kit = previous.orElseGet(() -> InstructorBrandKit.builder().userId(currentUserId).createdAt(now).build());
        kit.setDisplayName(name == null ? null : name.trim());
        kit.setLogoLightKey(lightKey);
        kit.setLogoDarkKey(darkKey);
        kit.setBrandColor(brand);
        kit.setAccentColor(accent);
        kit.setUpdatedAt(now);
        InstructorBrandKit saved = kits.save(kit);
        // a replaced logo object stays: course styles copy the key, and a style must keep drawing
        return view(saved, currentUserId);
    }

    @Override
    @Transactional
    public BrandTemplateView importTemplate(String currentUserId, ImportBrandTemplateCommand command) {
        String name = command == null ? null : Text.blankToNull(command.name());
        if (name == null || name.trim().length() > MAX_TEMPLATE_NAME) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "name is required and at most " + MAX_TEMPLATE_NAME + " characters");
        }
        String sourceKey = command.sourceKey();
        String lower = sourceKey == null ? "" : sourceKey.toLowerCase(Locale.ROOT);
        if (sourceKey == null || !sourceKey.startsWith(sourcePrefix(currentUserId)) || sourceKey.contains("..")
                || !(lower.endsWith(".pptx") || lower.endsWith(".potx"))) {
            throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "That file is not your template upload");
        }
        if (templates.countByUserId(currentUserId) >= MAX_TEMPLATES) {
            throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "TEMPLATE_LIMIT");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        InstructorBrandTemplate saved = templates.save(InstructorBrandTemplate.builder().id(UUID.randomUUID().toString())
                .userId(currentUserId).name(name.trim()).sourceKey(sourceKey).status(BrandTemplateStatus.READING)
                .createdAt(now).updatedAt(now).build());
        events.publishBrandTemplateImportRequested(new BrandTemplateImportRequestedEvent(saved.getId(), currentUserId, sourceKey,
                templatePrefix(currentUserId, saved.getId())));
        return templateView(saved);
    }

    @Override
    @Transactional
    public BrandTemplateView saveMapping(String currentUserId, String templateId, SaveTemplateMappingCommand command) {
        InstructorBrandTemplate template = ownTemplate(currentUserId, templateId);
        if (template.getStatus() != BrandTemplateStatus.NEEDS_REVIEW && template.getStatus() != BrandTemplateStatus.READY) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "TEMPLATE_NOT_READ");
        }
        LessonStyleSpec.Mapping mapping = command == null ? null : command.mapping();
        if (mapping == null) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "mapping is required");
        }
        Set<Integer> indexes = layoutIndexes(parse(template.getLayoutsJson()));
        for (Integer index : new Integer[]{mapping.title(), mapping.bullets(), mapping.code(), mapping.compare(), mapping.takeaway()}) {
            if (index == null || !indexes.contains(index)) {
                throw new BadRequestException(ErrorCode.BAD_REQUEST, "mapping must name a layout of the template for every kind");
            }
        }
        template.setMappingJson(json.valueToTree(mapping).toString());
        template.setStatus(BrandTemplateStatus.READY);
        template.setUpdatedAt(LocalDateTime.now(clock));
        return templateView(templates.save(template));
    }

    @Override
    @Transactional
    public void deleteTemplate(String currentUserId, String templateId) {
        InstructorBrandTemplate template = ownTemplate(currentUserId, templateId);
        templates.deleteById(template.getId());
        // a course that took this template keeps a copy that still names its images and file (BR-AIS-13)
        if (!styles.existsByTemplateId(template.getId())) {
            deleteAfterCommit(objectKeys(template));
        }
    }

    @Override
    @Transactional
    public void templateImported(BrandTemplateImportedCommand result) {
        Optional<InstructorBrandTemplate> found = result.templateId() == null ? Optional.empty() : templates.findById(result.templateId());
        if (found.isEmpty()) {
            // deleted while it was being read: the images the worker wrote are nobody's
            Set<String> keys = new LinkedHashSet<>();
            LessonStyleAssets.keysOfLayouts(result.layouts(), keys);
            log.info("A template import names no template templateId={} images={}", result.templateId(), keys.size());
            deleteAfterCommit(keys.stream().filter(key -> key.startsWith("instructors/") && key.contains("/brand/templates/")
                    && !key.contains("..")).toList());
            return;
        }
        InstructorBrandTemplate template = found.get();
        if (template.getStatus() != BrandTemplateStatus.READING) {
            return;
        }
        template.setAspect(result.aspect());
        template.setLayoutsJson(text(result.layouts()));
        template.setMappingJson(text(result.mapping()));
        template.setThemeJson(text(result.theme()));
        template.setReplacedFontsJson(text(result.replacedFonts()));
        template.setWarningsJson(text(result.warnings()));
        template.setFailureCode(null);
        template.setStatus(BrandTemplateStatus.NEEDS_REVIEW);
        template.setUpdatedAt(LocalDateTime.now(clock));
        templates.save(template);
    }

    @Override
    @Transactional
    public void templateImportFailed(String templateId, String code) {
        Optional<InstructorBrandTemplate> found = templateId == null ? Optional.empty() : templates.findById(templateId);
        if (found.isEmpty() || found.get().getStatus() != BrandTemplateStatus.READING) {
            return;
        }
        InstructorBrandTemplate template = found.get();
        template.setStatus(BrandTemplateStatus.FAILED);
        template.setFailureCode(code == null || code.isBlank() ? "READ_FAILED" : code.length() > 30 ? code.substring(0, 30) : code);
        template.setUpdatedAt(LocalDateTime.now(clock));
        templates.save(template);
    }

    /** A template of the caller's, or 404: another user's template is not told apart from a missing one. */
    private InstructorBrandTemplate ownTemplate(String userId, String templateId) {
        return templates.findById(templateId).filter(template -> userId != null && userId.equals(template.getUserId()))
                .orElseThrow(() -> new NotFoundException("Template not found with id: " + templateId));
    }

    private BrandKitView view(InstructorBrandKit kit, String userId) {
        List<BrandTemplateView> templateViews = templates.findByUserId(userId).stream().map(this::templateView).toList();
        Set<String> keys = new LinkedHashSet<>();
        if (kit != null) {
            addKey(keys, kit.getLogoLightKey());
            addKey(keys, kit.getLogoDarkKey());
        }
        templateViews.forEach(template -> LessonStyleAssets.keysOfLayouts(template.layouts(), keys));
        if (kit == null) {
            return new BrandKitView(null, null, null, null, null, 0, null, templateViews, LessonStyleAssets.sign(keys, storage));
        }
        return new BrandKitView(kit.getDisplayName(), kit.getLogoLightKey(), kit.getLogoDarkKey(), kit.getBrandColor(),
                kit.getAccentColor(), kit.getVersion() == null ? 0 : kit.getVersion(), kit.getUpdatedAt(), templateViews,
                LessonStyleAssets.sign(keys, storage));
    }

    private BrandTemplateView templateView(InstructorBrandTemplate t) {
        return new BrandTemplateView(t.getId(), t.getName(), t.getStatus().name(), t.getFailureCode(), t.getAspect(),
                parse(t.getLayoutsJson()), parse(t.getMappingJson()), parse(t.getThemeJson()), parse(t.getReplacedFontsJson()),
                parse(t.getWarningsJson()), t.getCreatedAt());
    }

    private void checkLogoKey(String userId, String key, String stored) {
        if (key == null) {
            return;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        // a key outside the caller's own prefix is somebody else's file or no upload of ours
        if (!key.startsWith(logoPrefix(userId)) || key.contains("..")
                || !(lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg"))) {
            throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "That logo is not yours");
        }
        if (key.equals(stored)) {
            return;
        }
        // the file is read once, when it is first named: the browser's content type proves nothing (BR-AIS-06)
        byte[] bytes = storage.readObject(key)
                .orElseThrow(() -> new BadRequestException(ErrorCode.BAD_REQUEST, "LOGO_NOT_UPLOADED"));
        if (bytes.length > MAX_LOGO_BYTES) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "A logo must be at most 2 MB");
        }
        if (!startsWith(bytes, PNG_MAGIC) && !startsWith(bytes, JPEG_MAGIC)) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "LOGO_NOT_IMAGE");
        }
    }

    private static boolean startsWith(byte[] bytes, byte[] magic) {
        if (bytes.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if (bytes[i] != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static String color(String field, String value) {
        String text = Text.blankToNull(value);
        if (text == null) {
            return null;
        }
        if (!HEX.matcher(text.trim()).matches()) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, field + " must be a #RRGGBB colour");
        }
        return text.trim().toUpperCase(Locale.ROOT);
    }

    private static void requireSize(long size, long max, String message) {
        if (size <= 0 || size > max) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, message);
        }
    }

    private static void addKey(Set<String> keys, String key) {
        if (key != null && !key.isBlank()) {
            keys.add(key);
        }
    }

    private static Set<Integer> layoutIndexes(JsonNode layouts) {
        Set<Integer> indexes = new HashSet<>();
        if (layouts != null && layouts.isArray()) {
            layouts.forEach(layout -> {
                if (layout.path("index").isInt()) {
                    indexes.add(layout.path("index").asInt());
                }
            });
        }
        return indexes;
    }

    private List<String> objectKeys(InstructorBrandTemplate template) {
        Set<String> keys = new LinkedHashSet<>();
        addKey(keys, template.getSourceKey());
        try {
            JsonNode layouts = template.getLayoutsJson() == null ? null : json.readTree(template.getLayoutsJson());
            LessonStyleAssets.keysOfLayouts(layouts, keys);
        } catch (JsonProcessingException e) {
            log.warn("Template layouts are not JSON templateId={}", template.getId());
        }
        return List.copyOf(keys);
    }

    private JsonNode parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.toString();
    }

    static String logoPrefix(String userId) {
        return brandPrefix(userId) + "logos/";
    }

    static String sourcePrefix(String userId) {
        return brandPrefix(userId) + "sources/";
    }

    static String templatePrefix(String userId, String templateId) {
        return brandPrefix(userId) + "templates/" + templateId + "/";
    }

    static String brandPrefix(String userId) {
        return "instructors/" + userId + "/brand/";
    }

    /** Objects cannot roll back, so they go only once the row change is final. */
    private void deleteAfterCommit(List<String> keys) {
        if (keys.isEmpty()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            storage.deleteObjects(keys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storage.deleteObjects(keys);
            }
        });
    }
}
