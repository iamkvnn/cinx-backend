package com.cinx.notification.entitlement.infrastructure.messaging.consumer;

import com.cinx.notification.entitlement.infrastructure.persistence.EntitlementFeatureProjection;
import com.cinx.notification.entitlement.infrastructure.persistence.EntitlementFeatureProjectionRepository;
import com.cinx.notification.entitlement.infrastructure.persistence.EntitlementProjectionRepository;
import com.cinx.notification.shared.infrastructure.messaging.InboxMessageRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EntitlementNotificationListenerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    @Mock private InboxMessageRepository inbox;
    @Mock private EntitlementProjectionRepository projections;
    @Mock private EntitlementFeatureProjectionRepository features;

    @Test
    void storesAFeatureWithoutALimitWithANullLimit() throws Exception {
        JsonNode event = mapper.readTree("""
                {"userId":"u1","entitlementVersion":3,"accessStatus":"ACTIVE","features":[
                  {"key":"assistant.credits","enabled":true,"limit":3000},
                  {"key":"campus.zone.host","enabled":true,"limit":null},
                  {"key":"learning.lab.runs","enabled":true,"quotaLimit":5}]}""");
        when(projections.findById("u1")).thenReturn(Optional.empty());

        new EntitlementNotificationListener(mapper, inbox, projections, features).onSnapshot(event, "m1");

        ArgumentCaptor<EntitlementFeatureProjection> saved = ArgumentCaptor.forClass(EntitlementFeatureProjection.class);
        verify(features).deleteAllByUserId("u1");
        verify(features, times(3)).save(saved.capture());
        assertThat(saved.getAllValues())
                .extracting(EntitlementFeatureProjection::getFeatureKey, EntitlementFeatureProjection::getQuotaLimit)
                .containsExactly(tuple("assistant.credits", 3000L), tuple("campus.zone.host", null), tuple("learning.lab.runs", 5L));
    }
}
