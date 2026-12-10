package com.cinx.learning.config;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.services.s3.model.ObjectCannedACL;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class S3ConfigPathStyleTest {

    private String presign(boolean pathStyle) {
        S3Config config = new S3Config();
        ReflectionTestUtils.setField(config, "region", "us-east-1");
        ReflectionTestUtils.setField(config, "accessKey", "test-key");
        ReflectionTestUtils.setField(config, "secretKey", "test-secret");
        ReflectionTestUtils.setField(config, "endpoint", "http://localhost:9000");
        ReflectionTestUtils.setField(config, "pathStyle", pathStyle);

        try (S3Presigner presigner = config.s3Presigner()) {
            PutObjectRequest put = PutObjectRequest.builder()
                    .bucket("cinx-uploads").key("avatars/a.png")
                    .contentType("image/png").acl(ObjectCannedACL.PUBLIC_READ).build();
            return presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(15)).putObjectRequest(put).build()).url().toString();
        }
    }

    @Test
    void pathStyleKeepsTheBucketInThePath() {
        assertThat(presign(true)).startsWith("http://localhost:9000/cinx-uploads/avatars/a.png?");
    }

    @Test
    void defaultStaysVirtualHosted() {
        assertThat(presign(false)).startsWith("http://cinx-uploads.localhost:9000/avatars/a.png?");
    }
}
