package com.cinx.user.shared.infrastructure.storage;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class PrivateCvPresignTest {

    @Tag("TC-TEACH-03-01")
    @Test
    void aCvLinkIsSignedAndExpiresInTenMinutes() {
        try (S3Presigner presigner = presigner()) {
            S3Service storage = new S3Service(presigner, mock(S3Client.class));
            ReflectionTestUtils.setField(storage, "bucketName", "cinx-uploads");

            String link = storage.presignedDownloadUrl("cvs/user-1/cv.pdf", Duration.ofMinutes(10));

            assertThat(link).startsWith("http://localhost:9000/cinx-uploads/cvs/user-1/cv.pdf?")
                    .contains("X-Amz-Signature=")
                    .contains("X-Amz-Expires=600");
        }
    }

    @Tag("TC-TEACH-03-01")
    @Test
    void theCvUploadLinkCarriesNoPublicAcl() {
        try (S3Presigner presigner = presigner()) {
            S3Service storage = new S3Service(presigner, mock(S3Client.class));
            ReflectionTestUtils.setField(storage, "bucketName", "cinx-uploads");

            String upload = storage.presignedPrivateUploadUrl("cvs/user-1/cv.pdf", "application/pdf", 1024);

            assertThat(upload).contains("X-Amz-Signature=")
                    .doesNotContainIgnoringCase("x-amz-acl")
                    .doesNotContainIgnoringCase("public-read");
        }
    }

    private static S3Presigner presigner() {
        return S3Presigner.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test-key", "test-secret")))
                .endpointOverride(URI.create("http://localhost:9000"))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }
}
