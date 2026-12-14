package com.swu.atch.reward.admin;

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
    static final String IN_USE_MESSAGE = "이미 보유하거나 지급받은 기록이 있어 등급 변경과 삭제가 불가능합니다. 지급 중지·재개로 관리해주세요.";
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
                        Objects.requireNonNull(keys.get(input.itemCode())), item.sha256()));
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
    public CharacterItem changeGrade(AdminPrincipal principal, Long id, ItemGrade grade) {
        var item = lockedItem(principal, id);
        if (item.getGrade() != grade) {
            requireUnused(item);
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

    @Transactional
    public DeletedItem delete(AdminPrincipal principal, Long id) {
        var item = lockedItem(principal, id);
        requireUnused(item);
        var deleted = new DeletedItem(item.getId(), item.getAssetKey(), item.getItemCode() != null && item.getAssetSha256() != null);
        items.delete(item);
        items.flush();
        return deleted;
    }

    private CharacterItem lockedItem(AdminPrincipal principal, Long id) {
        access.requireLocked(principal);
        if (id == null || id <= 0) throw new AdminItemException(HttpStatus.BAD_REQUEST, "INVALID_ITEM_ID", "아이템 ID는 양수여야 합니다.");
        return items.findByIdForUpdate(id).orElseThrow(() -> new AdminItemException(
                HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND", "아이템이 없거나 이미 삭제되었습니다. 목록을 새로고침해주세요."));
    }

    private void requireUnused(CharacterItem item) {
        var usage = items.findManagementUsage(List.of(item.getId()));
        if (usage.size() != 1 || usage.getFirst().getInUse()) {
            throw new AdminItemException(HttpStatus.CONFLICT, "ITEM_IN_USE", IN_USE_MESSAGE);
        }
    }

    public record DeletedItem(Long id, String assetKey, boolean registeredUpload) { }

    private boolean matches(CharacterItem saved, PreparedCharacterItem item) {
        var input = item.input();
        return saved.getName().equals(input.name().trim()) && saved.getGrade() == input.grade()
                && saved.getCategory() == input.category() && Objects.equals(saved.getAssetSha256(), item.sha256());
    }

    private AdminItemException conflict(String code) {
        return new AdminItemException(HttpStatus.CONFLICT, "ITEM_CODE_CONFLICT",
                "등록 코드 '" + code + "'가 다른 내용으로 사용 중입니다. 등록 목록을 확인해주세요.");
    }
}
