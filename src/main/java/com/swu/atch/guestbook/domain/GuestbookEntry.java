package com.swu.atch.guestbook.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "guestbook_entries")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GuestbookEntry {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, updatable = false)
    private UUID requestId;

    @Column(nullable = false, unique = true, length = 100, updatable = false)
    private String imageKey;

    @Column(nullable = false, length = 64, updatable = false)
    private String imageSha256;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant deletedAt;

    public GuestbookEntry(UUID requestId, String imageKey, String imageSha256) {
        this.requestId = requestId;
        this.imageKey = imageKey;
        this.imageSha256 = imageSha256;
    }

    public void remove() {
        if (deletedAt == null) deletedAt = Instant.now();
    }
}
