package com.cinx.learning.media.infrastructure.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

class S3ServiceTest {
    private final S3Client client = mock(S3Client.class);
    private final S3Service service = new S3Service(mock(S3Presigner.class), client);

    private S3Service withCdn(String cdn) {
        ReflectionTestUtils.setField(service, "bucketName", "cinx-uploads");
        ReflectionTestUtils.setField(service, "cdnUrl", cdn);
        return service;
    }

    @Test
    void anUploadedFileIsReadAtTheCdnAddressNotTheS3ApiEndpoint() {
        String url = withCdn("https://cdn.example.com").uploadFile("certificates/c1/a.png", new byte[]{1}, "image/png");

        assertThat(url).isEqualTo("https://cdn.example.com/certificates/c1/a.png");
        verify(client).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    void aTrailingSlashOnTheCdnAddressDoesNotDoubleUp() {
        assertThat(withCdn("https://cdn.example.com/").uploadFile("k.png", new byte[]{1}, "image/png"))
                .isEqualTo("https://cdn.example.com/k.png");
    }
}
