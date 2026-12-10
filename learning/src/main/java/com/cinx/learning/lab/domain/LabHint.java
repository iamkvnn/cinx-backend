package com.cinx.learning.lab.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A hint a learner opens in order. */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabHint {
    private String id;
    private int position;
    private String body;
}
