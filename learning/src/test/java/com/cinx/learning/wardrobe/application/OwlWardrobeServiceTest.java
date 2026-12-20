package com.cinx.learning.wardrobe.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.learning.engagement.application.IStreakService;
import com.cinx.learning.engagement.application.query.UserStreakView;
import com.cinx.learning.wardrobe.application.command.EquipOwlSkinsCommand;
import com.cinx.learning.wardrobe.application.query.OwlWardrobeView;
import com.cinx.learning.wardrobe.domain.OwlSkin;
import com.cinx.learning.wardrobe.domain.OwlSkinGrantRepository;
import com.cinx.learning.wardrobe.domain.OwlSkinRepository;
import com.cinx.learning.wardrobe.domain.OwlSkinSlot;
import com.cinx.learning.wardrobe.domain.OwlSkinUnlockRule;
import com.cinx.learning.wardrobe.domain.OwlWardrobeRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OwlWardrobeServiceTest {
    private static final String USER = "learner-1";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T03:00:00Z"), ZoneOffset.UTC);

    private final OwlSkinRepository skins = mock(OwlSkinRepository.class);
    private final OwlWardrobeRepository wardrobes = mock(OwlWardrobeRepository.class);
    private final OwlSkinGrantRepository grants = mock(OwlSkinGrantRepository.class);
    private final IStreakService streaks = mock(IStreakService.class);
    private final OwlWardrobeService service = new OwlWardrobeService(skins, wardrobes, grants, streaks, CLOCK);

    private static OwlSkin skin(String code, OwlSkinSlot slot, OwlSkinUnlockRule rule, Integer streakDays) {
        OwlSkin skin = new OwlSkin();
        skin.setCode(code);
        skin.setSlot(slot);
        skin.setUnlockRule(rule);
        skin.setStreakDays(streakDays);
        skin.setActive(true);
        return skin;
    }

    private void learnerHasBestStreak(int days) {
        when(streaks.getUserStreak(USER)).thenReturn(UserStreakView.builder().userId(USER).highestStreak(days).build());
    }

    private void noGrantsNoWardrobe() {
        when(skins.findAllByOrderBySortOrderAsc()).thenReturn(List.of(
                skin("streak-7", OwlSkinSlot.HEAD, OwlSkinUnlockRule.STREAK, 7),
                skin("free-hat", OwlSkinSlot.HEAD, OwlSkinUnlockRule.FREE, null)));
        when(grants.findByUserId(USER)).thenReturn(List.of());
        when(wardrobes.findByUserId(USER)).thenReturn(Optional.empty());
    }

    @Test
    @Tag("TC-GAM-03-01")
    void equippingALockedSkinOrOneInTheWrongSlotIsRefusedAndNothingIsSaved() {
        learnerHasBestStreak(3);
        noGrantsNoWardrobe();

        assertThatThrownBy(() -> service.equip(USER, new EquipOwlSkinsCommand(null, "streak-7", null, null, null)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(e.getMessage()).contains("still locked");
                });
        assertThatThrownBy(() -> service.equip(USER, new EquipOwlSkinsCommand("free-hat", null, null, null, null)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(e.getMessage()).contains("is not worn as PALETTE");
                });
        verify(wardrobes, never()).save(any());
    }

    @Test
    @Tag("TC-GAM-03-02")
    void aStreakSkinOpensWhenTheBestStreakReachesItsDays() {
        noGrantsNoWardrobe();

        learnerHasBestStreak(6);
        assertThat(unlockedOf("streak-7")).isFalse();

        learnerHasBestStreak(7);
        assertThat(unlockedOf("streak-7")).isTrue();
        assertThat(service.getWardrobe(USER).items()).filteredOn(i -> i.code().equals("streak-7")).singleElement()
                .satisfies(i -> assertThat(i.unlockedAt()).isNull());
    }

    private boolean unlockedOf(String code) {
        OwlWardrobeView view = service.getWardrobe(USER);
        return view.items().stream().filter(i -> i.code().equals(code)).findFirst().orElseThrow().unlocked();
    }
}
