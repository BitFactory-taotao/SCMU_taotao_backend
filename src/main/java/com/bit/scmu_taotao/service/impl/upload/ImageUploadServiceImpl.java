package com.bit.scmu_taotao.service.impl.upload;

import com.bit.scmu_taotao.config.storage.S3StorageProperties;
import com.bit.scmu_taotao.dto.upload.UploadImageResponse;
import com.bit.scmu_taotao.exception.ImageUploadException;
import com.bit.scmu_taotao.exception.StorageException;
import com.bit.scmu_taotao.service.storage.ObjectStorageService;
import com.bit.scmu_taotao.util.storage.ObjectKeyGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.bit.scmu_taotao.exception.ImageUploadException.Reason.INVALID_IMAGE;
import static com.bit.scmu_taotao.exception.ImageUploadException.Reason.INVALID_UPLOAD_REQUEST;
import static com.bit.scmu_taotao.exception.ImageUploadException.Reason.UPLOAD_ID_CONFLICT;
import static com.bit.scmu_taotao.exception.ImageUploadException.Reason.UPLOAD_RESULT_UNKNOWN;
import static com.bit.scmu_taotao.exception.ImageUploadException.Reason.UPLOAD_UNAVAILABLE;

@Slf4j
@Service
@RequiredArgsConstructor
public class ImageUploadServiceImpl {

    private static final Pattern USER_ID_SEGMENT = Pattern.compile("[a-zA-Z0-9_-]+");

    private final ObjectStorageService objectStorageService;
    private final S3StorageProperties s3Properties;

    public UploadImageResponse uploadImage(MultipartFile file, String userId) {
        validate(file);

        String objectKey = ObjectKeyGenerator.forUserImage(userId, file.getOriginalFilename());
        String contentType = file.getContentType() == null ? "application/octet-stream" : file.getContentType();

        try (InputStream inputStream = file.getInputStream()) {
            objectStorageService.putObject(objectKey, inputStream, file.getSize(), contentType);
            String imageUrl = objectStorageService.getObjectUrl(objectKey);

            log.info("image uploaded, userId={}, key={}", userId, objectKey);
            return new UploadImageResponse(objectKey, imageUrl, file.getSize(), contentType, file.getOriginalFilename());
        } catch (Exception e) {
            log.error("image upload failed, userId={}", userId, e);
            throw new StorageException("图片上传失败");
        }
    }

    public UploadImageResponse uploadImage(MultipartFile file, String userId, UUID uploadId) {
        if (!s3Properties.isIdempotentUploadEnabled()) {
            throw new ImageUploadException(UPLOAD_UNAVAILABLE, "幂等上传暂未启用");
        }
        if (!USER_ID_SEGMENT.matcher(userId).matches()) {
            throw new ImageUploadException(INVALID_UPLOAD_REQUEST, "当前用户标识不支持幂等上传");
        }
        try {
            validate(file);
        } catch (StorageException e) {
            throw new ImageUploadException(INVALID_IMAGE, e.getMessage());
        }

        String objectKey = ObjectKeyGenerator.forUploadId(userId, uploadId);
        String sha256 = calculateSha256(file);
        String contentType = file.getContentType();
        try {
            Optional<ObjectStorageService.ImageMetadata> stored = objectStorageService.findImage(objectKey);
            if (stored.isPresent()) {
                return existingImage(file, objectKey, sha256, stored.get());
            }

            boolean created;
            try {
                created = objectStorageService.putImageIfAbsent(objectKey, file::getInputStream, file.getSize(),
                        contentType, sha256);
            } catch (StorageException e) {
                // 写入结果未知时用固定对象键查询；本次请求不再发起写入
                created = false;
            }

            if (created) {
                log.info("image uploaded, userId={}, key={}", userId, objectKey);
                return imageResponse(file, objectKey, contentType);
            }

            ObjectStorageService.ImageMetadata metadata = objectStorageService.findImage(objectKey)
                    .orElseThrow(ImageUploadServiceImpl::unknownUploadResult);
            return existingImage(file, objectKey, sha256, metadata);
        } catch (StorageException e) {
            throw unknownUploadResult();
        }
    }

    private UploadImageResponse existingImage(MultipartFile file, String objectKey, String sha256,
                                               ObjectStorageService.ImageMetadata metadata) {
        if (metadata.sha256() == null) {
            throw unknownUploadResult();
        }
        if (!sha256.equals(metadata.sha256())) {
            throw new ImageUploadException(UPLOAD_ID_CONFLICT, "uploadId 已用于其他图片，请为新图片使用新的 uploadId");
        }
        return imageResponse(file, objectKey, metadata.contentType());
    }

    private UploadImageResponse imageResponse(MultipartFile file, String objectKey, String contentType) {
        return new UploadImageResponse(objectKey, objectStorageService.getObjectUrl(objectKey), file.getSize(),
                contentType, file.getOriginalFilename());
    }

    private static ImageUploadException unknownUploadResult() {
        return new ImageUploadException(UPLOAD_RESULT_UNKNOWN, "上传结果暂无法确认，请使用原 uploadId 重试");
    }

    private String calculateSha256(MultipartFile file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (DigestInputStream stream = new DigestInputStream(file.getInputStream(), digest)) {
                stream.transferTo(OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new ImageUploadException(INVALID_IMAGE, "读取上传图片失败");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行环境不支持 SHA-256", e);
        }
    }

    private void validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new StorageException("文件不能为空");
        }

        long maxBytes = s3Properties.getMaxFileSize().toBytes();
        if (file.getSize() > maxBytes) {
            throw new StorageException("文件大小超过限制: " + s3Properties.getMaxFileSize());
        }

        String originalFilename = file.getOriginalFilename();
        String ext = extractExt(originalFilename);

        Set<String> allowed = s3Properties.getAllowedTypes().stream()
                .map(v -> v.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());

        if (!allowed.isEmpty() && !allowed.contains(ext)) {
            throw new StorageException("文件类型不支持: " + ext);
        }

        String contentType = file.getContentType();
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
            throw new StorageException("仅允许上传图片文件");
        }
    }

    private String extractExt(String filename) {
        return ObjectKeyGenerator.extractExt(filename, "");
    }
}
