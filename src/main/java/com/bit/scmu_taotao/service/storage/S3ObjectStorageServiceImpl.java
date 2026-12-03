package com.bit.scmu_taotao.service.storage;

import com.bit.scmu_taotao.config.storage.S3StorageProperties;
import com.bit.scmu_taotao.exception.StorageException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetUrlRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class S3ObjectStorageServiceImpl implements ObjectStorageService {

    private static final String SHA256_METADATA = "sha256";

    private final S3Client s3Client;
    private final S3StorageProperties properties;

    @Override
    public String putObject(String objectKey, InputStream inputStream, long contentLength, String contentType) {
        try {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(properties.getBucket())
                    .key(objectKey)
                    .contentType(contentType)
                    .build();

            s3Client.putObject(request, RequestBody.fromInputStream(inputStream, contentLength));
            return objectKey;
        } catch (Exception e) {
            log.error("S3 putObject failed, key={}", objectKey, e);
            throw new StorageException("上传到对象存储失败");
        }
    }

    @Override
    public Optional<ImageMetadata> findImage(String objectKey) {
        try {
            HeadObjectResponse response = s3Client.headObject(builder -> builder
                    .bucket(properties.getBucket())
                    .key(objectKey));
            String sha256 = response.metadata().get(SHA256_METADATA);
            if (sha256 == null) {
                sha256 = response.sdkHttpResponse().firstMatchingHeader("x-oss-meta-sha256").orElse(null);
            }
            return Optional.of(new ImageMetadata(sha256, response.contentType()));
        } catch (SdkException e) {
            if (e instanceof S3Exception s3Error && s3Error.statusCode() == 404) {
                return Optional.empty();
            }
            log.warn("S3 headObject failed, key={}", objectKey, e);
            throw new StorageException("查询对象状态失败");
        }
    }

    @Override
    public boolean putImageIfAbsent(String objectKey, InputStreamSource content, long contentLength,
                                    String contentType, String sha256) {
        requireUnversionedBucket();

        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(objectKey)
                .contentType(contentType)
                .metadata(Map.of(SHA256_METADATA, sha256))
                .overrideConfiguration(config -> config.putHeader("x-oss-forbid-overwrite", "true"))
                .build();

        try (UploadContentStreams streams = new UploadContentStreams(content)) {
            s3Client.putObject(request, RequestBody.fromContentProvider(streams, contentLength, contentType));
            return true;
        } catch (SdkException e) {
            if (e instanceof S3Exception s3Error && s3Error.statusCode() == 409
                    && s3Error.awsErrorDetails() != null
                    && "FileAlreadyExists".equals(s3Error.awsErrorDetails().errorCode())) {
                return false;
            }
            log.warn("S3 conditional putObject failed, key={}", objectKey, e);
            throw new StorageException("写入对象存储失败");
        } catch (IOException | UncheckedIOException e) {
            log.warn("S3 upload stream failed, key={}", objectKey, e);
            throw new StorageException("读取上传文件失败");
        }
    }

    private void requireUnversionedBucket() {
        String status;
        try {
            status = s3Client.getBucketVersioning(builder -> builder.bucket(properties.getBucket())).statusAsString();
        } catch (SdkException e) {
            log.warn("S3 getBucketVersioning failed, bucket={}", properties.getBucket(), e);
            throw new StorageException("查询存储桶版本状态失败");
        }
        // OSS 在开启或暂停版本控制时会忽略禁止覆盖请求头
        if (status != null && !status.isBlank()) {
            log.warn("S3 conditional upload requires an unversioned bucket, status={}", status);
            throw new StorageException("存储桶版本状态不支持禁止覆盖");
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        try {
            DeleteObjectRequest request = DeleteObjectRequest.builder()
                    .bucket(properties.getBucket())
                    .key(objectKey)
                    .build();
            s3Client.deleteObject(request);
        } catch (Exception e) {
            log.error("S3 deleteObject failed, key={}", objectKey, e);
            throw new StorageException("删除对象失败");
        }
    }

    @Override
    public String getObjectUrl(String objectKey) {
        try {
            return s3Client.utilities()
                    .getUrl(GetUrlRequest.builder()
                            .bucket(properties.getBucket())
                            .key(objectKey)
                            .build())
                    .toExternalForm();
        } catch (Exception e) {
            log.error("S3 getObjectUrl failed, key={}", objectKey, e);
            throw new StorageException("生成对象访问地址失败");
        }
    }

    private static final class UploadContentStreams implements ContentStreamProvider, AutoCloseable {
        private final InputStreamSource source;
        private InputStream current;

        private UploadContentStreams(InputStreamSource source) {
            this.source = source;
        }

        @Override
        public InputStream newStream() {
            try {
                close();
                current = source.getInputStream();
                return current;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void close() throws IOException {
            if (current != null) {
                current.close();
                current = null;
            }
        }
    }
}