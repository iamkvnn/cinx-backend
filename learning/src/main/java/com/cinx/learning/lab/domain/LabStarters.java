package com.cinx.learning.lab.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The learner's starter code (BR-LAB-05). FUNCTION: the runtime's stub template filled from the signature, as LeetCode
 * shows it. PROGRAM: the solution with the region between its BEGIN SOLUTION and END SOLUTION marker lines turned into a TODO.
 */
public final class LabStarters {
    static final String TODO = "TODO: viết phần này";

    private LabStarters() {
    }

    public static String function(LabSignature signature, LabRuntime runtime) {
        if (!runtime.supportsFunctionMode()) {
            throw new IllegalArgumentException(runtime.id() + " has no FUNCTION mode");
        }
        List<LabSignature.Param> params = signature.params();
        String ret = typeOf(runtime, signature.returnType(), false);
        String names = params.stream().map(LabSignature.Param::name).collect(Collectors.joining(", "));
        String typed = params.stream()
                .map(p -> nameFirst(runtime)
                        ? p.name() + ": " + typeOf(runtime, p.type(), true)
                        : typeOf(runtime, p.type(), true) + " " + p.name())
                .collect(Collectors.joining(", "));
        String docs = params.stream()
                .map(p -> " * @param {" + typeOf(runtime, p.type(), true) + "} " + p.name())
                .collect(Collectors.joining("\n"));
        return runtime.stub()
                .replace("{fn}", signature.functionName())
                .replace("{paramDocs}", docs)
                .replace("{params}", typed)
                .replace("{names}", names)
                .replace("{ret}", ret);
    }

    /** The solution with every complete marker region replaced; a solution without markers is returned whole. */
    public static String program(String solution, LabRuntime runtime) {
        if (solution == null) {
            return null;
        }
        String comment = runtime.lineComment();
        List<String> out = new ArrayList<>();
        String[] lines = solution.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].stripLeading();
            int end = trimmed.startsWith(comment + " BEGIN SOLUTION") ? endOf(lines, i + 1, comment) : -1;
            if (end < 0) {
                out.add(lines[i]);
                continue;
            }
            String indent = lines[i].substring(0, lines[i].length() - trimmed.length());
            out.add(runtime.language().equals("python") ? indent + "pass  # " + TODO : indent + comment + " " + TODO);
            i = end;
        }
        return String.join("\n", out);
    }

    /**
     * A project file's starter: the solution with each BEGIN SOLUTION to END SOLUTION region turned into a TODO. The
     * markers are comment lines in {@code //}, {@code #}, {@code --} or {@code <!-- -->} syntax; a file without a
     * complete region is returned whole.
     */
    public static String file(String path, String solution) {
        if (solution == null) {
            return null;
        }
        boolean python = path != null && path.endsWith(".py");
        List<String> out = new ArrayList<>();
        String[] lines = solution.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].stripLeading();
            String syntax = markerSyntax(trimmed, "BEGIN SOLUTION");
            int end = syntax == null ? -1 : endOfRegion(lines, i + 1);
            if (end < 0) {
                out.add(lines[i]);
                continue;
            }
            String indent = lines[i].substring(0, lines[i].length() - trimmed.length());
            out.add(indent + switch (syntax) {
                case "<!--" -> "<!-- " + TODO + " -->";
                case "#" -> python ? "pass  # " + TODO : "# " + TODO;
                default -> syntax + " " + TODO;
            });
            i = end;
        }
        return String.join("\n", out);
    }

    /** The comment syntax of a marker line ({@code //}, {@code #}, {@code --}, {@code <!--}), or null when the line is not that marker */
    private static String markerSyntax(String trimmed, String marker) {
        for (String syntax : List.of("//", "#", "--")) {
            if (trimmed.startsWith(syntax + " " + marker)) {
                return syntax;
            }
        }
        return trimmed.startsWith("<!--") && trimmed.substring(4).stripLeading().startsWith(marker) ? "<!--" : null;
    }

    private static int endOfRegion(String[] lines, int from) {
        for (int j = from; j < lines.length; j++) {
            if (markerSyntax(lines[j].stripLeading(), "END SOLUTION") != null) {
                return j;
            }
        }
        return -1;
    }

    private static int endOf(String[] lines, int from, String comment) {
        for (int j = from; j < lines.length; j++) {
            if (lines[j].stripLeading().startsWith(comment + " END SOLUTION")) {
                return j;
            }
        }
        return -1;
    }

    private static boolean nameFirst(LabRuntime runtime) {
        return runtime.language().equals("python") || runtime.language().equals("typescript");
    }

    /** A value type in the runtime's spelling; arrays nest the runtime's list template. */
    static String typeOf(LabRuntime runtime, String type, boolean parameter) {
        int depth = type.endsWith("[][]") ? 2 : type.endsWith("[]") ? 1 : 0;
        String base = type.replace("[]", "");
        String spelled = runtime.types().get(base);
        if (spelled == null) {
            throw new IllegalArgumentException(runtime.id() + " has no spelling for " + base);
        }
        String list = runtime.types().getOrDefault("list", "{t}[]");
        for (int d = 0; d < depth; d++) {
            spelled = list.replace("{t}", spelled);
        }
        boolean byReference = depth > 0 ? runtime.byReference().contains("list") : runtime.byReference().contains(base);
        return parameter && byReference ? spelled + "&" : spelled;
    }
}
