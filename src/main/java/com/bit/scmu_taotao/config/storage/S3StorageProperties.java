package com.bit.scmu_taotao.config.storage;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Data
@ConfigurationProperties(prefix = "storage.s3")
public class S3StorageProperties {
    private String endpoint;
    private String region = "cn-shanghai";
    private String bucket;
    private String accessKey;
    private String secretKey;
    private boolean pathStyleAccess = false;
    private boolean idempotentUploadEnabled = false;
    private Duration apiCallAttemptTimeout = Duration.ofSeconds(8);
    private Duration apiCallTimeout = Duration.ofSeconds(15);
    private DataSize maxFileSize = DataSize.ofMegabytes(5);
    private List<String> allowedTypes = new ArrayList<>();
}