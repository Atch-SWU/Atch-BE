package com.swu.atch.guestbook;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

@Component
class GuestbookInk {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int WIDTH = 1161;
    private static final int HEIGHT = 1039;
    private final BufferedImage mask;

    GuestbookInk() throws IOException {
        try (var stream = new ClassPathResource("static/leaflet/assets/guestbook/mask.png").getInputStream()) {
            mask = ImageIO.read(stream);
        }
    }

    // 원본 파일을 공개하지 않고 메모지 안의 필기 투명도만 추출한다.
    byte[] normalize(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new GuestbookException(HttpStatus.CONTENT_TOO_LARGE, "INK_TOO_LARGE", "메모는 1MB까지 저장할 수 있어요.");
        }
        if (bytes.length < 33 || ByteBuffer.wrap(bytes).getLong() != 0x89504E470D0A1A0AL) throw invalid();
        var reader = ImageIO.getImageReadersByFormatName("PNG").next();
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(stream, true, true);
            if (reader.getWidth(0) != WIDTH || reader.getHeight(0) != HEIGHT) throw invalid();
            var raw = reader.read(0);
            if (!raw.getColorModel().hasAlpha()) throw invalid();
            BufferedImage ink = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
            int pixels = 0;
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int alpha = (raw.getRGB(x, y) >>> 24) * (mask.getRGB(x, y) >>> 24) / 255;
                    if (alpha == 0) continue;
                    ink.setRGB(x, y, (alpha << 24) | 0x1f1f21);
                    pixels++;
                }
            }
            if (pixels == 0 || pixels > WIDTH * HEIGHT / 2) throw invalid();
            var output = new ByteArrayOutputStream();
            ImageIO.write(ink, "png", output);
            return output.toByteArray();
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException ex) {
            throw invalid();
        } finally {
            reader.dispose();
        }
    }

    private GuestbookException invalid() {
        return new GuestbookException(HttpStatus.BAD_REQUEST, "INVALID_INK", "메모지 안에 손글씨를 남겨 주세요.");
    }
}
