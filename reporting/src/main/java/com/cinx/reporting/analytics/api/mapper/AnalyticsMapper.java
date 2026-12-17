package com.cinx.reporting.analytics.api.mapper;

import com.cinx.reporting.analytics.api.dto.request.ProductEventRequest;
import com.cinx.reporting.analytics.api.dto.response.EventDefinitionResponse;
import com.cinx.reporting.analytics.api.dto.response.IngestResponse;
import com.cinx.reporting.analytics.application.command.IncomingEvent;
import com.cinx.reporting.analytics.application.query.EventDefinitionView;
import com.cinx.reporting.analytics.application.query.IngestResult;
import org.mapstruct.Mapper;

import java.util.List;

@Mapper(componentModel = "spring")
public interface AnalyticsMapper {
    IncomingEvent toCommand(ProductEventRequest request);

    List<IncomingEvent> toCommands(List<ProductEventRequest> requests);

    IngestResponse toDto(IngestResult result);

    List<EventDefinitionResponse> toCatalog(List<EventDefinitionView> views);
}
