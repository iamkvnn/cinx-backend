package com.cinx.learning.catalog.infrastructure.persistence;


import com.cinx.common.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ManyToOne;
import lombok.*;
import lombok.experimental.SuperBuilder;

@Entity(name = "QuizOption")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class QuizOptionJpaEntity extends BaseEntity {
    @Column(length = 2000)
    private String optionText;
    private Boolean isCorrect;
    private Integer optionOrder;
    @Column(length = 2000)
    private String matchText;

    @ManyToOne
    private QuizQuestionJpaEntity quizQuestion;
}

