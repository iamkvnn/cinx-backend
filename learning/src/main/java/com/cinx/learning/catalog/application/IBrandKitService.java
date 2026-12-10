package com.cinx.learning.catalog.application;

import com.cinx.learning.catalog.application.command.BrandTemplateImportedCommand;
import com.cinx.learning.catalog.application.command.CreateBrandKitUploadCommand;
import com.cinx.learning.catalog.application.command.ImportBrandTemplateCommand;
import com.cinx.learning.catalog.application.command.SaveBrandKitCommand;
import com.cinx.learning.catalog.application.command.SaveTemplateMappingCommand;
import com.cinx.learning.catalog.application.query.BrandKitUploadView;
import com.cinx.learning.catalog.application.query.BrandKitView;
import com.cinx.learning.catalog.application.query.BrandTemplateView;

/** An instructor's own brand kit and PowerPoint templates (BR-AIS-01). Every method acts on the caller's own kit only. */
public interface IBrandKitService {
    BrandKitView get(String currentUserId);

    /** A private PUT URL for a logo or a template under the caller's brand prefix. */
    BrandKitUploadView createUpload(String currentUserId, CreateBrandKitUploadCommand command);

    /** Stores the kit with its colours raised for contrast; a logo key must be the caller's own PNG or JPEG. */
    BrandKitView save(String currentUserId, SaveBrandKitCommand command);

    /** Adds a template in READING and asks the render worker to read it; 409 TEMPLATE_LIMIT beyond three. */
    BrandTemplateView importTemplate(String currentUserId, ImportBrandTemplateCommand command);

    /** Confirms which layout each scene kind uses; the template becomes READY. */
    BrandTemplateView saveMapping(String currentUserId, String templateId, SaveTemplateMappingCommand command);

    /** Removes the template; courses keep the copy they made (BR-AIS-13). */
    void deleteTemplate(String currentUserId, String templateId);

    /** The worker's read of a template; a no-op for a template that is gone or no longer READING. */
    void templateImported(BrandTemplateImportedCommand result);

    /** The worker could not read the template. */
    void templateImportFailed(String templateId, String code);
}
