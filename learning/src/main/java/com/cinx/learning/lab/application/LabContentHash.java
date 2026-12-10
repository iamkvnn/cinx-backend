package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.kind.LabKinds;
import com.cinx.learning.lab.domain.LabLesson;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** SHA-256 of everything a release would snapshot, in a fixed order; a check and a release match on it. */
final class LabContentHash {
    private static final ObjectMapper JSON = new ObjectMapper();

    private LabContentHash() {
    }

    static String of(LabLesson lab) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("kind", lab.getKind());
        content.put("gradingMode", lab.getGradingMode());
        content.put("mode", lab.getMode());
        content.put("signature", lab.getSignature());
        content.put("referenceRuntimeId", lab.getReferenceRuntimeId());
        content.put("statement", lab.getStatement());
        content.put("estimatedMinutes", lab.getEstimatedMinutes());
        content.put("passScore", lab.getPassScore().stripTrailingZeros().toPlainString());
        content.put("maxSubmissions", lab.getMaxSubmissions());
        content.put("timeLimitMs", lab.getTimeLimitMs());
        content.put("memoryLimitMb", lab.getMemoryLimitMb());
        content.put("comparator", lab.getComparator());
        content.put("floatTolerance", lab.getFloatTolerance());
        content.put("sqlSetup", lab.getSqlSetup());
        content.put("languages", lab.getLanguages().stream().map(l -> new Object[]{
                l.getRuntimeId(), l.getPosition(), l.getStarterCode(), l.isStarterEdited(), l.getSolutionCode()}).toList());
        content.put("cases", lab.getTestCases().stream().map(c -> new Object[]{
                c.getId(), c.getPosition(), c.getName(), c.getInput(), c.getExpected(), c.isExpectedLocked(), c.isVisible(), c.getWeight()}).toList());
        content.put("hints", lab.getHints().stream().map(h -> h.getBody()).toList());
        if (lab.getStackId() != null) {
            content.put("stackId", lab.getStackId());
            content.put("files", lab.getFiles().stream().map(f -> new Object[]{
                    f.getPath(), f.getRole(), f.getPosition(), f.getSolutionContent(), f.getStarterContent(), f.isStarterEdited()}).toList());
        }
        LabKinds.of(lab.getKind()).hashContent(lab, content);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(content));
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot hash a lab draft", e);
        }
    }
}
