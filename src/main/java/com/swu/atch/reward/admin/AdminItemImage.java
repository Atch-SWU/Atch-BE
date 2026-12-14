package com.swu.atch.reward.admin;

import com.swu.atch.reward.domain.ItemCategory;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

// 등록과 교체에서 같은 기준으로 실제 이미지 형식·크기·해시를 확인한다.
record AdminItemImage(byte[] bytes, String sha256, String contentType, String extension) {
    private static final long MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DIMENSION = 4096;

    static AdminItemImage read(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > MAX_BYTES) {
            throw invalid("이미지는 한 장당 2MB까지 등록할 수 있습니다.");
        }
        try {
            byte[] image = file.getBytes();
            String format = readFormat(image);
            String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image));
            return new AdminItemImage(image, sha256, "image/" + format, format.equals("jpeg") ? "jpg" : "png");
        } catch (IOException ex) {
            throw invalid("이미지 파일을 읽을 수 없습니다. 파일을 다시 선택해 주세요.");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    String newStorageKey(String prefix, ItemCategory category, String directory) {
        // 캐시된 주소를 유지하고 동시 업로드가 서로 덮어쓰지 않도록 새 키를 사용한다.
        return prefix + category.name().toLowerCase(Locale.ROOT) + "/" + directory + "/" + UUID.randomUUID() + "." + extension;
    }

    private static String readFormat(byte[] image) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(image))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw invalid("PNG 또는 JPEG 이미지 파일을 선택해 주세요.");
            var reader = readers.next();
            try {
                reader.setInput(stream);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if ((!format.equals("png") && !format.equals("jpeg"))
                        || reader.getWidth(0) > MAX_DIMENSION || reader.getHeight(0) > MAX_DIMENSION) {
                    throw invalid("이미지는 PNG·JPEG 형식이며 가로·세로 각각 4096px까지 지원합니다.");
                }
                reader.read(0);
                return format;
            } finally {
                reader.dispose();
            }
        }
    }

    private static AdminItemException invalid(String message) {
        return new AdminItemException(HttpStatus.BAD_REQUEST, "INVALID_ITEM_UPLOAD", message);
    }
}
