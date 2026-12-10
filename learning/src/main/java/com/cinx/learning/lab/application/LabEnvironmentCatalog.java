package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabEnvironment;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The images, machine size, session rules, script limits and egress hosts of {@code contracts/labs/cinx-lab-environments.yaml},
 * copied onto the classpath by the build; no other image id is accepted.
 */
@Component
public class LabEnvironmentCatalog {
    static final String RESOURCE = "contracts/labs/cinx-lab-environments.yaml";

    private final Map<String, LabEnvironment> images;
    private final Machine machine;
    private final Session session;
    private final Scripts scripts;
    private final Preview preview;
    private final List<String> egress;
    private final Recipe recipe;
    private final String rootFeature;

    LabEnvironmentCatalog() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            JsonNode root = new ObjectMapper(new YAMLFactory()).readTree(in);
            this.images = readImages(root.path("images"));
            JsonNode m = root.path("machine");
            this.machine = new Machine(m.path("cpus").asInt(1), m.path("memoryMb").asInt(1024), m.path("diskMb").asInt(2048),
                    m.path("pidsLimit").asInt(512), m.path("user").asText("learner"), m.path("workDir").asText("/home/learner/lab"));
            JsonNode s = root.path("session");
            this.session = new Session(s.path("defaultMinutes").asInt(60), s.path("minMinutes").asInt(15), s.path("maxMinutes").asInt(120),
                    s.path("idleMinutes").asInt(15), s.path("authorIdleMinutes").asInt(30), s.path("queueLeaveSeconds").asInt(120),
                    s.path("minStartMinutes").asInt(5));
            JsonNode c = root.path("scripts");
            this.scripts = new Scripts(c.path("setupTimeoutSec").asInt(300), c.path("checkTimeoutSec").asInt(30),
                    c.path("solveTimeoutSec").asInt(300), c.path("messageChars").asInt(500), c.path("maxScriptBytes").asInt(32768),
                    c.path("maxSteps").asInt(20));
            JsonNode p = root.path("preview");
            List<Integer> forbidden = new ArrayList<>();
            p.path("forbiddenPorts").forEach(x -> forbidden.add(x.asInt()));
            this.preview = new Preview(p.path("minPort").asInt(80), p.path("maxPort").asInt(65535), forbidden, p.path("maxPorts").asInt(3),
                    p.path("maxLabelChars").asInt(24));
            List<String> hosts = new ArrayList<>();
            root.path("egress").forEach(x -> hosts.add(x.asText()));
            this.egress = List.copyOf(hosts);
            this.recipe = readRecipe(root.path("recipe"));
            this.rootFeature = root.path("profiles").path("ROOT").path("feature").asText("studio.lab.environment.root");
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot load the lab environment catalog " + RESOURCE, failure);
        }
    }

    public List<LabEnvironment> all() {
        return List.copyOf(images.values());
    }

    public Optional<LabEnvironment> find(String id) {
        return Optional.ofNullable(id == null ? null : images.get(id));
    }

    public Machine machine() {
        return machine;
    }

    public Session session() {
        return session;
    }

    public Scripts scripts() {
        return scripts;
    }

    public Preview preview() {
        return preview;
    }

    /** The hosts the egress proxy allows, without the leading dot that marks "and subdomains" in the file */
    public List<String> egressHosts() {
        return egress.stream().map(h -> h.startsWith(".") ? h.substring(1) : h).toList();
    }

    /** What a recipe may contain: the allow-lists and the limits of the catalog's {@code recipe} section */
    public Recipe recipe() {
        return recipe;
    }

    /** The entitlement feature a ROOT profile needs */
    public String rootFeature() {
        return rootFeature;
    }

    /** {@code packages} are the names a recipe may add; {@code packageInfo} what Studio's picker shows of each */
    public record Recipe(int maxPackages, int maxFiles, int maxFileBytes, int maxLearnerScriptBytes, List<String> packages,
                         List<RecipeService> services, List<PackageInfo> packageInfo, int maxAppCommandChars) {
        public Optional<RecipeService> service(String id) {
            return services.stream().filter(s -> s.id().equals(id)).findFirst();
        }
    }

    /** A service a recipe may run; {@code images} is null when every image offers it */
    public record PackageInfo(String name, String category, String description, List<String> preinstalled) {
    }

    public record RecipeService(String id, String label, String description, List<String> images, List<String> editable, List<Integer> ports,
                                String test) {
        public boolean offeredOn(String imageId) {
            return images == null || images.contains(imageId);
        }
    }

    public record Machine(int cpus, int memoryMb, int diskMb, int pidsLimit, String user, String workDir) {
    }

    public record Session(int defaultMinutes, int minMinutes, int maxMinutes, int idleMinutes, int authorIdleMinutes,
                          int queueLeaveSeconds, int minStartMinutes) {
    }

    public record Scripts(int setupTimeoutSec, int checkTimeoutSec, int solveTimeoutSec, int messageChars, int maxScriptBytes, int maxSteps) {
    }

    public record Preview(int minPort, int maxPort, List<Integer> forbiddenPorts, int maxPorts, int maxLabelChars) {
    }

    private static Recipe readRecipe(JsonNode r) {
        List<RecipeService> services = new ArrayList<>();
        for (JsonNode s : r.path("services")) {
            List<Integer> ports = new ArrayList<>();
            s.path("ports").forEach(x -> ports.add(x.asInt()));
            services.add(new RecipeService(s.path("id").asText(), s.path("label").asText(), s.path("description").asText(""),
                    s.has("images") ? strings(s.path("images")) : null, strings(s.path("editable")), List.copyOf(ports), s.path("test").asText("")));
        }
        // a package is an object (catalog 1.2); a bare name is read too
        List<PackageInfo> packages = new ArrayList<>();
        for (JsonNode p : r.path("packages")) {
            packages.add(p.isObject()
                    ? new PackageInfo(p.path("name").asText(), p.path("category").asText("cli"), p.path("description").asText(""), strings(p.path("preinstalled")))
                    : new PackageInfo(p.asText(), "cli", "", List.of()));
        }
        return new Recipe(r.path("maxPackages").asInt(30), r.path("maxFiles").asInt(50), r.path("maxFileBytes").asInt(262144),
                r.path("maxLearnerScriptBytes").asInt(32768), packages.stream().map(PackageInfo::name).toList(), List.copyOf(services),
                List.copyOf(packages), r.path("app").path("maxCommandChars").asInt(500));
    }

    private static List<String> strings(JsonNode list) {
        List<String> result = new ArrayList<>();
        list.forEach(x -> result.add(x.asText()));
        return List.copyOf(result);
    }

    private static Map<String, LabEnvironment> readImages(JsonNode list) {
        Map<String, LabEnvironment> result = new LinkedHashMap<>();
        for (JsonNode i : list) {
            List<String> tools = new ArrayList<>();
            i.path("tools").forEach(x -> tools.add(x.asText()));
            List<String> services = new ArrayList<>();
            i.path("services").forEach(x -> services.add(x.asText()));
            LabEnvironment image = new LabEnvironment(i.path("id").asText(), i.path("label").asText(), i.path("image").asText(), tools, services);
            result.put(image.id(), image);
        }
        return result;
    }
}
