package com.cinx.learning.catalog.application;

import java.util.concurrent.atomic.AtomicReference;
import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.SaveLessonStyleCommand;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.CourseLessonStyleView;
import com.cinx.learning.catalog.application.query.LessonStyleSnapshot;
import com.cinx.learning.catalog.application.query.UserView;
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
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The lesson style of a course: one stored row per course with a version, or, until someone saves one, the default drawn
 * from the course owner's brand kit (BR-AIS-02). The brand is always the owner's, whoever on the team asks.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CourseLessonStyleService implements ICourseLessonStyleService {
    private static final String DEFAULT_RESOURCE = "lesson-style/default.json";
    private static final String FALLBACK_NAME = "Cinx";
    private static final int MAX_NAME = 60;

    private final CourseLessonStyleRepository styles;
    private final InstructorBrandKitRepository kits;
    private final InstructorBrandTemplateRepository templates;
    private final AiLessonBuildRepository builds;
    private final LessonRepository lessons;
    private final CatalogLookup catalogLookup;
    private final ICourseAccessService courseAccess;
    private final InstructorDirectory instructors;
    private final LessonStyleChecker checker;
    private final ObjectStorage storage;
    private final ObjectMapper json;
    private final Clock clock;
    private final AtomicReference<ObjectNode> defaultSpec = new AtomicReference<>();

    @Override
    @Transactional(readOnly = true)
    public CourseLessonStyleView get(String currentUserId, String courseId) {
        CourseInfo course = course(courseId);
        // the style is the team's: anyone else is not told the course exists
        if (!courseAccess.hasCourseCapability(currentUserId, course, CourseMembershipRole.EDITOR)) {
            throw Courses.notFound(courseId);
        }
        Optional<CourseLessonStyle> stored = styles.findByCourseId(courseId);
        if (stored.isPresent()) {
            return view(courseId, parse(stored.get().getSpecJson()), stored.get().getSource().name(), stored.get().getVersion(),
                    stored.get().getTemplateId());
        }
        return view(courseId, derivedDefault(course.getInstructorId()), LessonStyleSource.DEFAULT.name(), 0, null);
    }

    @Override
    @Transactional
    public CourseLessonStyleView save(String currentUserId, String courseId, SaveLessonStyleCommand command) {
        CourseInfo course = course(courseId);
        if (!courseAccess.hasCourseCapability(currentUserId, course, CourseMembershipRole.EDITOR)) {
            throw Courses.notFound(courseId);
        }
        // BR-AIS-04: an EDITOR exports with the style and cannot change it
        if (!courseAccess.hasCourseCapability(currentUserId, course, CourseMembershipRole.MANAGER)) {
            throw new ForbiddenException(ErrorCode.INSTRUCTOR_ACCESS_REQUIRED, "Only an owner or course manager can change the lesson style");
        }
        if (course.getStatus() == CourseStatus.ARCHIVED) {
            throw new ForbiddenException(ErrorCode.COURSE_ARCHIVED, "Archived courses cannot be edited");
        }
        if (course.getPublishStatus() == CoursePublishStatus.WAITING_APPROVAL) {
            throw new ForbiddenException(ErrorCode.COURSE_WAITING_APPROVAL, "Courses waiting for approval cannot be edited");
        }
        LessonStyleSource source = sourceOf(command);
        String ownerId = course.getInstructorId();
        ObjectNode spec;
        String templateId = null;
        switch (source) {
            case COZX -> {
                spec = requireSpec(command);
                // a template copy belongs to source TEMPLATE only
                spec.putNull("template");
            }
            case TEMPLATE -> {
                InstructorBrandTemplate template = ownerTemplate(ownerId, command.templateId());
                spec = command.spec() == null ? derivedDefault(ownerId) : requireSpec(command);
                spec.set("template", templateCopy(template));
                templateId = template.getId();
            }
            default -> spec = derivedDefault(ownerId);
        }
        checkLogos(ownerId, spec);
        JsonNode checked = checker.check(spec).spec();

        LocalDateTime now = LocalDateTime.now(clock);
        Optional<CourseLessonStyle> row = styles.findByCourseIdForUpdate(courseId);
        int version = row.map(style -> style.getVersion() + 1).orElse(1);
        CourseLessonStyle saved = styles.save(CourseLessonStyle.builder().courseId(courseId).version(version).source(source)
                .specJson(checked.toString()).templateId(templateId).updatedBy(currentUserId)
                .createdAt(row.map(CourseLessonStyle::getCreatedAt).orElse(now)).updatedAt(now).build());
        return view(courseId, checked, source.name(), saved.getVersion(), templateId);
    }

    @Override
    public JsonNode check(JsonNode spec) {
        return checker.check(spec).spec();
    }

    @Override
    @Transactional(readOnly = true)
    public LessonStyleSnapshot snapshot(String courseId) {
        Optional<CourseLessonStyle> stored = styles.findByCourseId(courseId);
        if (stored.isPresent()) {
            return new LessonStyleSnapshot(parse(stored.get().getSpecJson()), stored.get().getVersion());
        }
        return new LessonStyleSnapshot(derivedDefault(course(courseId).getInstructorId()), 0);
    }

    private CourseInfo course(String courseId) {
        return catalogLookup.course(courseId).orElseThrow(() -> Courses.notFound(courseId));
    }

    private CourseLessonStyleView view(String courseId, JsonNode style, String source, int version, String templateId) {
        return new CourseLessonStyleView(style, source, version, templateId, outdatedLessons(courseId, version),
                LessonStyleAssets.sign(LessonStyleAssets.keysOfStyle(style), storage));
    }

    /** Lessons whose newest attached export of a kind was made with another style version; a build from before styles counts as 0. */
    private List<CourseLessonStyleView.OutdatedLesson> outdatedLessons(String courseId, int version) {
        Map<String, AiLessonBuild> newest = new LinkedHashMap<>();
        for (AiLessonBuild build : builds.findAttachedByCourseId(courseId)) {
            if (build.getAttachedLessonId() != null) {
                newest.putIfAbsent(build.getAttachedLessonId() + ":" + build.getKind(), build);
            }
        }
        Set<String> lessonIds = new LinkedHashSet<>();
        newest.values().stream().filter(build -> (build.getStyleVersion() == null ? 0 : build.getStyleVersion()) != version)
                .forEach(build -> lessonIds.add(build.getAttachedLessonId()));
        return lessonIds.stream().map(id -> new CourseLessonStyleView.OutdatedLesson(id, lessons.findByCourseAndStableId(courseId, id)
                .stream().map(Lesson::getTitle).filter(title -> title != null && !title.isBlank()).findFirst().orElse(""))).toList();
    }

    private static LessonStyleSource sourceOf(SaveLessonStyleCommand command) {
        try {
            return LessonStyleSource.valueOf(command == null || command.source() == null ? "" : command.source());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "source must be COZX, TEMPLATE or DEFAULT");
        }
    }

    private static ObjectNode requireSpec(SaveLessonStyleCommand command) {
        if (command.spec() == null || !command.spec().isObject()) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "spec is required for this source");
        }
        return ((ObjectNode) command.spec()).deepCopy();
    }

    /** A READY template of the course owner; anybody else's is a 404, as for the brand kit. */
    private InstructorBrandTemplate ownerTemplate(String ownerId, String templateId) {
        if (templateId == null || templateId.isBlank()) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "templateId is required for source TEMPLATE");
        }
        InstructorBrandTemplate template = templates.findById(templateId).filter(found -> ownerId.equals(found.getUserId()))
                .orElseThrow(() -> new NotFoundException("Template not found with id: " + templateId));
        if (template.getStatus() != BrandTemplateStatus.READY || template.getAspect() == null || template.getLayoutsJson() == null
                || template.getMappingJson() == null) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "TEMPLATE_NOT_READY");
        }
        return template;
    }

    /** The copy the style keeps (BR-AIS-13): what was read, so a later delete or replace of the template changes nothing. */
    private ObjectNode templateCopy(InstructorBrandTemplate template) {
        ObjectNode copy = json.createObjectNode();
        copy.put("templateId", template.getId());
        copy.put("aspect", template.getAspect());
        copy.set("layouts", parse(template.getLayoutsJson()));
        copy.set("mapping", parse(template.getMappingJson()));
        copy.put("sourceKey", template.getSourceKey());
        return copy;
    }

    /** A logo must be a file the course owner's kit could hold; nobody else's object may be drawn or signed. */
    private static void checkLogos(String ownerId, JsonNode spec) {
        for (String side : new String[]{"light", "dark"}) {
            JsonNode key = spec.path("logo").path(side);
            if (key.isTextual() && (!key.asText().startsWith(BrandKitService.logoPrefix(ownerId)) || key.asText().contains(".."))) {
                throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "That logo is not the course owner's");
            }
        }
    }

    /** The Cinx default with the owner's name, logo and colours; the same colours as the kit, raised wherever a pair would not read. */
    private ObjectNode derivedDefault(String ownerId) {
        ObjectNode spec = defaults().deepCopy();
        Optional<InstructorBrandKit> found = kits.findByUserId(ownerId);
        InstructorBrandKit kit = found.orElse(null);
        String name = kit == null ? null : kit.getDisplayName();
        if (name == null || name.isBlank()) {
            name = profileName(ownerId);
        }
        name = name == null || name.isBlank() ? FALLBACK_NAME : name.trim();
        spec.put("name", name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name);
        spec.set("logo", logo(kit));
        ObjectNode palette = (ObjectNode) spec.get("palette");
        if (kit != null && kit.getBrandColor() != null) {
            String brand = kit.getBrandColor();
            palette.put("brand", brand);
            palette.put("deep", mix(brand, "#000000", 0.5));
            palette.put("soft", mix(brand, "#FFFFFF", 0.85));
        }
        if (kit != null && kit.getAccentColor() != null) {
            String accent = kit.getAccentColor();
            palette.put("accent", accent);
            palette.put("accentInk", LessonStyleChecker.contrast("#111111", accent) >= LessonStyleChecker.contrast("#FFFFFF", accent)
                    ? "#111111" : "#FFFFFF");
        }
        return checker.check(spec).spec();
    }

    private JsonNode logo(InstructorBrandKit kit) {
        if (kit == null || (kit.getLogoLightKey() == null && kit.getLogoDarkKey() == null)) {
            return json.nullNode();
        }
        ObjectNode logo = json.createObjectNode();
        if (kit.getLogoLightKey() != null) {
            logo.put("light", kit.getLogoLightKey());
        }
        if (kit.getLogoDarkKey() != null) {
            logo.put("dark", kit.getLogoDarkKey());
        }
        return logo;
    }

    /** The owner's profile name, for a kit with no display name (BR-AIS-10); the style still stands without it. */
    private String profileName(String ownerId) {
        try {
            ApiResponse<UserView> profile = instructors.getInstructorById(ownerId);
            return profile == null || profile.data() == null ? null : profile.data().name();
        } catch (UpstreamCallException e) {
            log.warn("Lesson style default without the owner's name ownerId={}", ownerId);
            return null;
        }
    }

    private ObjectNode defaults() {
        ObjectNode loaded = defaultSpec.get();
        if (loaded == null) {
            try (InputStream in = new ClassPathResource(DEFAULT_RESOURCE).getInputStream()) {
                loaded = (ObjectNode) json.readTree(in);
            } catch (IOException e) {
                throw new IllegalStateException("The default lesson style is missing from the classpath", e);
            }
            defaultSpec.set(loaded);
        }
        return loaded;
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored lesson style is not JSON", e);
        }
    }

    private static String mix(String from, String to, double toShare) {
        int a = Integer.parseInt(from.substring(1), 16);
        int b = Integer.parseInt(to.substring(1), 16);
        int rgb = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int ca = (a >> shift) & 0xFF;
            int cb = (b >> shift) & 0xFF;
            rgb |= (int) Math.round(ca + (cb - ca) * toShare) << shift;
        }
        return String.format("#%06X", rgb);
    }
}
