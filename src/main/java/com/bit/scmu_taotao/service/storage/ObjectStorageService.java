package com.bit.scmu_taotao.service.storage;

import org.springframework.core.io.InputStreamSource;

import java.io.InputStream;
import java.util.Optional;

public interface ObjectStorageService {

    String putObject(String objectKey, InputStream inputStream, long contentLength, String contentType);

    Optional<ImageMetadata> findImage(String objectKey);

    // 对象已存在时返回 false
    boolean putImageIfAbsent(String objectKey, InputStreamSource content, long contentLength,
                             String contentType, String sha256);

    void deleteObject(String objectKey);

    String getObjectUrl(String objectKey);

    record ImageMetadata(String sha256, String contentType) {
    }
}