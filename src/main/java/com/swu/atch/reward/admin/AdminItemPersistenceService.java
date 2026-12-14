package com.swu.atch.reward.admin;

import com.swu.atch.common.exception.BusinessException;
import com.swu.atch.common.exception.ErrorCode;
import com.swu.atch.reward.domain.CharacterItem;
import com.swu.atch.reward.domain.ItemGrade;
import com.swu.atch.reward.repository.CharacterItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AdminItemPersistenceService {
    static final String DELETE_BLOCKED_MESSAGE = "이미 보유하거나 지급받은 기록이 있어 삭제할 수 없습니다. 신규 지급을 중단하려면 지급 중지를 선택해 주세요.";
    private final CharacterItemRepository items;
    private final AdminAccess access;

    @Transactional(readOnly = true)
    public Map<String, CharacterItem> existing(List<PreparedCharacterItem> prepared) {
        var existing = items.findAllByItemCodeIn(prepared.stream().map(item -> item.input().itemCode()).toList())
                .stream().collect(Collectors.toMap(CharacterItem::getItemCode, Function.identity()));
        for (var item : prepared) {
            var saved = existing.get(item.input().itemCode());
            if (saved != null && !matches(saved, item)) throw conflict(item.input().itemCode());
        }
        return existing;
    }

    @Transactional
    public List<CharacterItem> register(AdminPrincipal principal, List<PreparedCharacterItem> prepared, Map<String, String> keys) {
        access.requireLocked(principal);
        var existing = existing(prepared);
        var result = new ArrayList<CharacterItem>();
        for (var item : prepared) {
            var input = item.input();
            var saved = existing.get(input.itemCode());
            if (saved == null) {
                saved = items.save(CharacterItem.register(input.itemCode(), input.name(), input.grade(), input.category(),
                        Objects.requireNonNull(keys.get(input.itemCode())), item.image().sha256()));
            }
            result.add(saved);
        }
        items.flush();
        return result;
    }

    @Transactional(readOnly = true)
    public Set<String> referencedKeys(Collection<String> keys) {
        return items.findAllByAssetKeyIn(keys).stream().map(CharacterItem::getAssetKey).collect(Collectors.toSet());
    }

    @Transactional
    public CharacterItem rename(AdminPrincipal principal, Long id, String name) {
        var item = lockedItem(principal, id);
        try {
            item.rename(name);
        } catch (IllegalArgumentException ex) {
            throw new AdminItemException(HttpStatus.BAD_REQUEST, "INVALID_ITEM_NAME", ex.getMessage());
        }
        items.flush();
        return item;
    }

    @Transactional
    public CharacterItem changeGrade(AdminPrincipal principal, Long id, ItemGrade grade) {
        var item = lockedItem(principal, id);
        if (item.getGrade() != grade) {
            item.changeGrade(grade);
            items.flush();
        }
        return item;
    }

    @Transactional
    public CharacterItem changeActive(AdminPrincipal principal, Long id, boolean active) {
        var item = lockedItem(principal, id);
        item.changeActive(active);
        items.flush();
        return item;
    }

    @Transactional(readOnly = true)
    public CharacterItem imageEditTarget(AdminPrincipal principal, Long id, String expectedAssetKey) {
        if (!access.isCurrent(principal)) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        var item = items.findById(validId(id)).orElseThrow(this::missingItem);
        checkExpectedImage(item, expectedAssetKey);
        return item;
    }

    @Transactional
    public CharacterItem replaceImage(AdminPrincipal principal, Long id, String expectedAssetKey,
            String newAssetKey, String imageHash) {
        var item = lockedItem(principal, id);
        // S3에 업로드하는 동안 다른 운영진이 이미지를 먼저 바꿨을 수 있다.
        checkExpectedImage(item, expectedAssetKey);
        item.replaceImage(newAssetKey, imageHash);
        items.flush();
        return item;
    }

    @Transactional
    public DeletedItem delete(AdminPrincipal principal, Long id) {
        var item = lockedItem(principal, id);
        requireUnused(item);
        var deleted = new DeletedItem(item.getId(), item.getAssetKey(), item.getAssetSha256() != null);
        items.delete(item);
        items.flush();
        return deleted;
    }

    private CharacterItem lockedItem(AdminPrincipal principal, Long id) {
        access.requireLocked(principal);
        return items.findByIdForUpdate(validId(id)).orElseThrow(this::missingItem);
    }

    private Long validId(Long id) {
        if (id == null || id <= 0) throw new AdminItemException(HttpStatus.BAD_REQUEST, "INVALID_ITEM_ID", "아이템 ID는 양수여야 합니다.");
        return id;
    }

    private AdminItemException missingItem() {
        return new AdminItemException(HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND", "아이템이 없거나 이미 삭제되었습니다. 목록을 새로고침해 주세요.");
    }

    private void checkExpectedImage(CharacterItem item, String expectedAssetKey) {
        if (!item.getAssetKey().equals(expectedAssetKey)) {
            throw new AdminItemException(HttpStatus.CONFLICT, "ITEM_IMAGE_CHANGED",
                    "목록을 연 뒤 아이템 이미지가 변경되었습니다. 최신 이미지를 확인하고 다시 선택해 주세요.");
        }
    }

    private void requireUnused(CharacterItem item) {
        var usage = items.findManagementUsage(List.of(item.getId()));
        if (usage.size() != 1 || usage.getFirst().getInUse()) {
            throw new AdminItemException(HttpStatus.CONFLICT, "ITEM_IN_USE", DELETE_BLOCKED_MESSAGE);
        }
    }

    public record DeletedItem(Long id, String assetKey, boolean managedUpload) { }

    private boolean matches(CharacterItem saved, PreparedCharacterItem item) {
        var input = item.input();
        return saved.getName().equals(input.name().trim()) && saved.getGrade() == input.grade()
                && saved.getCategory() == input.category() && Objects.equals(saved.getAssetSha256(), item.image().sha256());
    }

    private AdminItemException conflict(String code) {
        return new AdminItemException(HttpStatus.CONFLICT, "ITEM_CODE_CONFLICT",
                "등록 코드 '" + code + "'가 다른 내용으로 사용 중입니다. 등록 목록을 확인해주세요.");
    }
}
