package com.swu.atch.guestbook.repository;

import com.swu.atch.guestbook.domain.GuestbookEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GuestbookEntryRepository extends JpaRepository<GuestbookEntry, Long> {
    Optional<GuestbookEntry> findByRequestId(UUID requestId);
    Optional<GuestbookEntry> findByIdAndDeletedAtIsNull(Long id);
    Page<GuestbookEntry> findByDeletedAtIsNullOrderByIdDesc(Pageable page);
    List<GuestbookEntry> findTop50ByDeletedAtIsNullAndIdLessThanOrderByIdDesc(Long id);
}
