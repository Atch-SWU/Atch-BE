package com.swu.atch.guestbook;

import com.swu.atch.guestbook.domain.GuestbookEntry;
import com.swu.atch.guestbook.repository.GuestbookEntryRepository;
import com.swu.atch.reward.admin.AdminAccess;
import com.swu.atch.reward.admin.AdminPrincipal;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
@RequiredArgsConstructor
@Slf4j
public class GuestbookService {
    private final GuestbookEntryRepository entries;
    private final GuestbookStorage storage;
    private final TransactionTemplate transactions;
    private final AdminAccess access;
    private final GuestbookUploadLimit uploads;

    public record Note(Long id, Instant createdAt) {
        static Note of(GuestbookEntry entry) {
            return new Note(entry.getId(), entry.getCreatedAt());
        }
    }

    public record Gallery(List<Note> notes, int pages, long total) {}

    Gallery page(int page) {
        if (page < 0 || page > Integer.MAX_VALUE / 6) {
            throw new GuestbookException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "페이지 번호를 확인해 주세요.");
        }
        var result = entries.findByDeletedAtIsNullOrderByIdDesc(PageRequest.of(page, 6));
        return new Gallery(result.map(Note::of).getContent(), result.getTotalPages(), result.getTotalElements());
    }

    byte[] image(long id) {
        return storage.download(entries.findByIdAndDeletedAtIsNull(id).orElseThrow(this::missing).getImageKey());
    }

    Note save(UUID browserId, UUID requestId, byte[] png) {
        String digest = sha256(png);
        var existing = entries.findByRequestId(requestId);
        if (existing.isPresent()) return repeated(existing.get(), digest);

        var slot = uploads.reserve(browserId);
        try {
            return upload(requestId, png, digest);
        } catch (RuntimeException ex) {
            // 저장 실패나 동시 재전송으로 롤백된 요청은 횟수에서 제외한다.
            uploads.release(slot);
            if (ex instanceof DataIntegrityViolationException) {
                return repeated(entries.findByRequestId(requestId).orElseThrow(() -> ex), digest);
            }
            throw ex;
        }
    }

    private Note upload(UUID requestId, byte[] png, String digest) {
        // 별도 키로 업로드해 동시 요청이 서로의 이미지를 덮어쓰지 않도록 한다.
        String key = "guestbook/" + UUID.randomUUID() + ".png";
        storage.upload(key, png);
        return transactions.execute(status -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int outcome) {
                    if (outcome == STATUS_ROLLED_BACK) {
                        try {
                            storage.delete(key);
                        } catch (RuntimeException ex) {
                            log.warn("방명록 업로드 취소 후 파일 정리 실패. key={}", key);
                        }
                    }
                }
            });
            return Note.of(entries.saveAndFlush(new GuestbookEntry(requestId, key, digest)));
        });
    }

    private Note repeated(GuestbookEntry entry, String digest) {
        if (entry.getDeletedAt() != null) throw new GuestbookException(
                HttpStatus.GONE, "NOTE_REMOVED", "운영진이 삭제한 메모입니다.");
        if (!digest.equals(entry.getImageSha256())) throw new GuestbookException(
                HttpStatus.CONFLICT, "REQUEST_CONFLICT", "같은 요청에 다른 손글씨가 들어 있어요.");
        return Note.of(entry);
    }

    // DB에서 먼저 비공개로 전환한다. S3 장애가 있으면 같은 삭제를 재시도할 수 있다.
    void delete(AdminPrincipal principal, long id) {
        String key = transactions.execute(status -> {
            access.requireLocked(principal);
            var entry = entries.findById(id).orElseThrow(this::missing);
            entry.remove();
            return entry.getImageKey();
        });
        storage.delete(key);
    }

    void export(OutputStream output) throws IOException {
        long before = Long.MAX_VALUE;
        try (var zip = new ZipOutputStream(output)) {
            while (true) {
                var batch = entries.findTop50ByDeletedAtIsNullAndIdLessThanOrderByIdDesc(before);
                if (batch.isEmpty()) break;
                for (var note : batch) {
                    byte[] png = storage.download(note.getImageKey());
                    zip.putNextEntry(new ZipEntry("atch-" + note.getId() + ".png"));
                    zip.write(png);
                    zip.closeEntry();
                    before = note.getId();
                }
            }
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private GuestbookException missing() {
        return new GuestbookException(HttpStatus.NOT_FOUND, "NOTE_NOT_FOUND", "방명록을 찾을 수 없어요.");
    }
}
