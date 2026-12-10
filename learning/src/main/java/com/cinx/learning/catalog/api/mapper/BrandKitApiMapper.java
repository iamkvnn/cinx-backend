package com.cinx.learning.catalog.api.mapper;

import com.cinx.learning.catalog.api.dto.request.CreateBrandKitUploadRequest;
import com.cinx.learning.catalog.api.dto.request.ImportBrandTemplateRequest;
import com.cinx.learning.catalog.api.dto.request.SaveBrandKitRequest;
import com.cinx.learning.catalog.api.dto.request.SaveTemplateMappingRequest;
import com.cinx.learning.catalog.api.dto.response.BrandKitResponse;
import com.cinx.learning.catalog.api.dto.response.BrandKitUploadResponse;
import com.cinx.learning.catalog.api.dto.response.BrandTemplateResponse;
import com.cinx.learning.catalog.application.command.CreateBrandKitUploadCommand;
import com.cinx.learning.catalog.application.command.ImportBrandTemplateCommand;
import com.cinx.learning.catalog.application.command.SaveBrandKitCommand;
import com.cinx.learning.catalog.application.command.SaveTemplateMappingCommand;
import com.cinx.learning.catalog.application.query.BrandKitUploadView;
import com.cinx.learning.catalog.application.query.BrandKitView;
import com.cinx.learning.catalog.application.query.BrandTemplateView;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface BrandKitApiMapper {
    SaveBrandKitCommand toCommand(SaveBrandKitRequest request);

    CreateBrandKitUploadCommand toCommand(CreateBrandKitUploadRequest request);

    ImportBrandTemplateCommand toCommand(ImportBrandTemplateRequest request);

    SaveTemplateMappingCommand toCommand(SaveTemplateMappingRequest request);

    BrandKitResponse toResponse(BrandKitView view);

    BrandTemplateResponse toResponse(BrandTemplateView view);

    BrandKitUploadResponse toResponse(BrandKitUploadView view);
}
