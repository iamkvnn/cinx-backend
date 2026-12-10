package com.cinx.learning.lab.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One test of a lab. Its id outlives edits, since attempt results name it; the name is optional ("Test N"). */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabTestCase {
    private String id;
    private int position;
    private String name;
    /** FUNCTION: one literal per parameter per line; PROGRAM: stdin */
    private String input;
    /** Filled by the reference solution on save, unless locked; null until then */
    private String expected;
    private boolean expectedLocked;
    private boolean visible;
    @Builder.Default
    private int weight = 1;
}
