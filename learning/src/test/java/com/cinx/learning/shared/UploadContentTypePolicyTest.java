package com.cinx.learning.shared;

import com.cinx.common.exception.BadRequestException;
import com.cinx.learning.catalog.application.ObjectStorage;
import com.cinx.learning.media.application.FileStorage;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UploadContentTypePolicyTest {
    @Test
    void bothUploadEndpointsAcceptEverySharedAttachmentType() {
        ObjectStorage courseStorage = mock(ObjectStorage.class);
        FileStorage learnerStorage = mock(FileStorage.class);
        when(courseStorage.generatePresignedUrl(anyString(), anyString())).thenReturn("https://upload.example/course");
        when(learnerStorage.generatePresignedUrl(anyString(), anyString())).thenReturn("https://upload.example/learner");
        var courseController = new com.cinx.learning.catalog.api.PresignedUrlController(courseStorage);
        var learnerController = new com.cinx.learning.media.api.PresignedUrlController(learnerStorage);

        for (String contentType : UploadContentTypePolicy.PUBLIC_ATTACHMENT_TYPES) {
            assertEquals(HttpStatus.OK, courseController.getPresignedUrl("attachment", contentType).getStatusCode());
            assertEquals(HttpStatus.OK, learnerController.getPresignedUrl("attachment", contentType).getStatusCode());
        }

        verify(courseStorage, times(UploadContentTypePolicy.PUBLIC_ATTACHMENT_TYPES.size()))
                .generatePresignedUrl(startsWith("courses/"), anyString());
        verify(learnerStorage, times(UploadContentTypePolicy.PUBLIC_ATTACHMENT_TYPES.size()))
                .generatePresignedUrl(startsWith("learning/"), anyString());
    }

    @Test
    void bothUploadEndpointsRejectSvg() {
        ObjectStorage courseStorage = mock(ObjectStorage.class);
        FileStorage learnerStorage = mock(FileStorage.class);
        var courseController = new com.cinx.learning.catalog.api.PresignedUrlController(courseStorage);
        var learnerController = new com.cinx.learning.media.api.PresignedUrlController(learnerStorage);

        assertThrows(BadRequestException.class, () -> courseController.getPresignedUrl("logo.svg", "image/svg+xml"));
        assertThrows(BadRequestException.class, () -> learnerController.getPresignedUrl("logo.svg", "image/svg+xml"));
        verifyNoInteractions(courseStorage, learnerStorage);
    }
}
