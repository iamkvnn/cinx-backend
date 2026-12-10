package com.cinx.learning.lab.domain;

import java.util.regex.Pattern;

/** Rules for the relative paths of a project's files, and the globs the stack catalog assigns roles by. */
public final class LabPaths {
    public static final int MAX_PATH_CHARS = 400;

    private LabPaths() {
    }

    /** Why the path cannot be a project file's, or null when it can: relative, no {@code ..}, no empty segment, at most 400 characters */
    public static String problem(String path) {
        if (path == null || path.isBlank()) {
            return "is required";
        }
        if (path.length() > MAX_PATH_CHARS) {
            return "at most " + MAX_PATH_CHARS + " characters";
        }
        if (path.startsWith("/") || path.contains("\\") || path.chars().anyMatch(c -> c < 32 || c == 127)) {
            return "must be a relative path with / separators";
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return "must not contain empty, . or .. segments";
            }
        }
        return null;
    }

    /** The lower-case extension after the last dot of the file name, or "" */
    public static String extension(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
    }

    /** Whether one path is a directory prefix of the other, which a file system cannot hold at once */
    public static boolean conflicts(String a, String b) {
        return a.startsWith(b + "/") || b.startsWith(a + "/");
    }

    /**
     * Whether a test report's file name denotes the project file at {@code path}: the path itself (a leading ./ aside), a
     * tail of it, or the dotted class name of a Java file.
     */
    public static boolean sameFile(String reported, String path) {
        if (reported == null || path == null) {
            return false;
        }
        String file = reported.startsWith("./") ? reported.substring(2) : reported;
        if (file.isEmpty()) {
            return false;
        }
        int dot = path.lastIndexOf('.');
        String dotted = (dot > path.lastIndexOf('/') ? path.substring(0, dot) : path).replace('/', '.');
        return file.equals(path) || path.endsWith("/" + file) || dotted.equals(file) || dotted.endsWith("." + file);
    }

    /** {@code **}/ spans directories (or none), {@code **} spans anything, {@code *} stays inside one segment */
    public static boolean matches(String glob, String path) {
        return Pattern.compile(regex(glob)).matcher(path).matches();
    }

    private static String regex(String glob) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' && glob.startsWith("**/", i)) {
                out.append("(?:.*/)?");
                i += 2;
            } else if (c == '*' && glob.startsWith("**", i)) {
                out.append(".*");
                i += 1;
            } else if (c == '*') {
                out.append("[^/]*");
            } else {
                out.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return out.toString();
    }
}
