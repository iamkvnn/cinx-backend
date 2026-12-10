package com.cinx.learning.lab.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The literals of a FUNCTION-mode test (BR-LAB-14): JSON, one per parameter per line; a tree in level order with null for
 * a missing child, a linked list as an array. The same rules as the Studio's {@code shared/lib/lab-values.ts}.
 */
public final class LabValues {
    public static final Set<String> SCALARS = Set.of("int", "long", "double", "bool", "string", "char");
    public static final Set<String> TYPES = Set.of(
            "int", "long", "double", "bool", "string", "char",
            "int[]", "long[]", "double[]", "bool[]", "string[]", "char[]",
            "int[][]", "string[][]", "char[][]",
            "ListNode", "TreeNode");

    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
    private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private LabValues() {
    }

    /** Why the literal is not a value of the type, or null when it is. */
    public static String check(String literal, String type) {
        if (literal == null || literal.isBlank()) {
            return "missing value";
        }
        JsonNode node;
        try {
            node = JSON.readTree(literal.trim());
        } catch (JsonProcessingException e) {
            return "not a JSON literal";
        }
        return node == null ? "missing value" : checkNode(node, type);
    }

    /** One message per problem in a test input, naming the line and parameter; empty when the input fits. */
    public static List<String> checkInput(String input, List<LabSignature.Param> params) {
        List<String> lines = lines(input);
        List<String> issues = new ArrayList<>();
        if (lines.size() != params.size()) {
            issues.add("expected " + params.size() + " line(s), one per parameter, got " + lines.size());
            return issues;
        }
        for (int i = 0; i < params.size(); i++) {
            String problem = check(lines.get(i), params.get(i).type());
            if (problem != null) {
                issues.add("line " + (i + 1) + " (" + params.get(i).name() + "): " + problem);
            }
        }
        return issues;
    }

    /** The input's lines, without carriage returns and without trailing blank lines. */
    public static List<String> lines(String input) {
        List<String> lines = new ArrayList<>(List.of((input == null ? "" : input).replace("\r", "").split("\n", -1)));
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isBlank()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    private static String checkNode(JsonNode node, String type) {
        if (type.equals("ListNode")) {
            return node.isArray() && all(node, n -> isInteger(n, INT_MIN, INT_MAX)) ? null : "needs a list like [1,2,3]";
        }
        if (type.equals("TreeNode")) {
            boolean ok = node.isArray() && all(node, n -> n.isNull() || isInteger(n, INT_MIN, INT_MAX))
                    && (node.isEmpty() || !node.get(0).isNull());
            return ok ? null : "needs a level-order tree like [3,9,20,null,null,15,7]";
        }
        if (type.endsWith("[][]")) {
            String inner = type.substring(0, type.length() - 4);
            if (!node.isArray() || !all(node, JsonNode::isArray)) {
                return "needs a 2-D array " + type;
            }
            for (JsonNode row : node) {
                for (JsonNode x : row) {
                    if (scalar(x, inner) != null) {
                        return "elements must be " + inner;
                    }
                }
            }
            return null;
        }
        if (type.endsWith("[]")) {
            String inner = type.substring(0, type.length() - 2);
            if (!node.isArray()) {
                return "needs an array " + type;
            }
            return all(node, x -> scalar(x, inner) == null) ? null : "elements must be " + inner;
        }
        return scalar(node, type);
    }

    private static String scalar(JsonNode node, String type) {
        return switch (type) {
            case "int" -> isInteger(node, INT_MIN, INT_MAX) ? null : "needs an int";
            case "long" -> isInteger(node, LONG_MIN, LONG_MAX) ? null : "needs a long";
            case "double" -> node.isNumber() ? null : "needs a number";
            case "bool" -> node.isBoolean() ? null : "needs true or false";
            case "string" -> node.isTextual() ? null : "needs a string in double quotes";
            case "char" -> node.isTextual() && node.asText().codePointCount(0, node.asText().length()) == 1
                    ? null : "needs one character in double quotes";
            default -> "unknown type " + type;
        };
    }

    private static boolean isInteger(JsonNode node, BigInteger min, BigInteger max) {
        if (!node.isIntegralNumber()) {
            return false;
        }
        BigInteger value = node.bigIntegerValue();
        return value.compareTo(min) >= 0 && value.compareTo(max) <= 0;
    }

    private static boolean all(JsonNode array, java.util.function.Predicate<JsonNode> test) {
        for (JsonNode x : array) {
            if (!test.test(x)) {
                return false;
            }
        }
        return true;
    }
}
