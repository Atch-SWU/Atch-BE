package com.swu.atch.reward.admin;

import com.swu.atch.common.exception.BusinessException;
import com.swu.atch.common.exception.ErrorCode;
import com.swu.atch.reward.asset.CharacterAssetProperties;
import com.swu.atch.reward.asset.CharacterAssetStorage;
import com.swu.atch.reward.asset.CharacterAssetUrls;
import com.swu.atch.reward.domain.CharacterItem;
import com.swu.atch.reward.domain.ItemGrade;
import com.swu.atch.reward.repository.CharacterItemRepository;
import com.swu.atch.reward.service.RewardResponses;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class AdminItemManagementService {
    private final AdminItemPersistenceService persistence;
    private final CharacterItemRepository items;
    private final RewardResponses responses;
    private final CharacterAssetUrls assetUrls;
    private final ObjectProvider<CharacterAssetStorage> storage;
    private final CharacterAssetProperties assetProperties;

    @Transactional(readOnly = true)
    public AdminItemPageResponse list(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new BusinessException(ErrorCode.INVALID_REQUEST);
        var result = items.findAll(PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id")));
        Map<Long, Boolean> usage = result.isEmpty() ? Map.of() : items.findManagementUsage(result.stream().map(CharacterItem::getId).toList())
                .stream().collect(Collectors.toMap(CharacterItemRepository.ManagementUsage::getItemId, CharacterItemRepository.ManagementUsage::getInUse));
        return new AdminItemPageResponse(result.stream().map(item -> describe(item, usage.getOrDefault(item.getId(), true))).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements(), result.hasNext());
    }

    public AdminItemManagementResponse changeGrade(AdminPrincipal principal, Long id, ItemGrade grade) {
        return describe(persistence.changeGrade(principal, id, grade));
    }

    public AdminItemManagementResponse rename(AdminPrincipal principal, Long id, String name) {
        return describe(persistence.rename(principal, id, name));
    }

    public AdminItemManagementResponse changeActive(AdminPrincipal principal, Long id, boolean active) {
        return describe(persistence.changeActive(principal, id, active));
    }

    public AdminItemManagementResponse replaceImage(AdminPrincipal principal, Long id, String expectedAssetKey, MultipartFile file) {
        var target = persistence.imageEditTarget(principal, id, expectedAssetKey);
        var image = AdminItemImage.read(file);
        var store = storage.getIfAvailable();
        if (store == null) {
            throw new AdminItemException(HttpStatus.SERVICE_UNAVAILABLE, "ITEM_STORAGE_UNAVAILABLE",
                    "이미지 저장소 설정을 확인해 주세요.");
        }
        String newAssetKey = image.newStorageKey(assetProperties.keyPrefix(), target.getCategory(), "catalog-" + id);

        try {
            store.put(newAssetKey, image.bytes(), image.contentType());
        } catch (RuntimeException ex) {
            // DB에 반영하기 전이므로 이번 요청이 생성한 키만 정리할 수 있다.
            discardNewUpload(store, newAssetKey);
            log.warn("아이템 이미지 업로드 실패. 아이템 ID={}, 원인={}", id, ex.getClass().getSimpleName());
            throw new AdminItemException(HttpStatus.SERVICE_UNAVAILABLE, "ITEM_IMAGE_UPLOAD_UNAVAILABLE",
                    "새 이미지를 저장하지 못했습니다. 기존 이미지를 유지했습니다.");
        }

        CharacterItem updated;
        try {
            updated = persistence.replaceImage(principal, id, expectedAssetKey, newAssetKey, image.sha256());
        } catch (AdminItemException | BusinessException ex) {
            discardNewUpload(store, newAssetKey);
            throw ex;
        } catch (RuntimeException ex) {
            // 커밋 응답을 받지 못하면 새 이미지도 이미 사용 중일 수 있다.
            log.warn("이미지 교체 결과 확인 필요. 아이템 ID={}, 새 이미지 키={}, 원인={}",
                    id, newAssetKey, ex.getClass().getSimpleName());
            throw ex;
        }
        // 새 응답은 새 URL을 사용하며, 이전 URL을 가져간 앱도 파일을 계속 읽을 수 있다.
        return describe(updated);
    }

    private void discardNewUpload(CharacterAssetStorage store, String key) {
        try {
            store.delete(key);
        } catch (RuntimeException ex) {
            log.warn("교체하지 못한 이미지 정리 보류. 이미지 키={}, 원인={}", key, ex.getClass().getSimpleName());
        }
    }

    public AdminItemDeletionResponse delete(AdminPrincipal principal, Long id) {
        // 별도 Bean의 트랜잭션이 커밋된 뒤에만 이미지에 접근한다. 커밋 결과가 불명확하면 여기로 진행하지 않는다.
        var deleted = persistence.delete(principal, id);
        if (!deleted.managedUpload() || assetUrls.resolve(deleted.assetKey()) == null) {
            return deleted(deleted.id(), "NOT_MANAGED", "아이템을 삭제했습니다. 운영진 업로드 파일이 아닌 이미지는 보존했습니다.");
        }
        try {
            if (!persistence.referencedKeys(List.of(deleted.assetKey())).isEmpty()) {
                return deleted(deleted.id(), "RETAINED_SHARED", "아이템을 삭제했습니다. 다른 아이템에서 사용하는 이미지는 보존했습니다.");
            }
            var store = storage.getIfAvailable();
            if (store == null) throw new IllegalStateException("이미지 저장소 설정이 없습니다.");
            store.delete(deleted.assetKey());
            return deleted(deleted.id(), "DELETED", "아이템과 이미지를 삭제했습니다.");
        } catch (RuntimeException ex) {
            log.warn("삭제한 아이템 이미지 정리 보류. 아이템 ID={}, 키={}, 원인={}", deleted.id(), deleted.assetKey(), ex.getClass().getSimpleName());
            return deleted(deleted.id(), "PENDING", "아이템은 삭제했지만 이미지 정리를 완료하지 못했습니다. 서버 로그의 이미지 키로 별도 정리가 필요합니다.");
        }
    }

    private AdminItemManagementResponse describe(CharacterItem item) {
        var usage = items.findManagementUsage(List.of(item.getId()));
        return describe(item, usage.isEmpty() || usage.getFirst().getInUse());
    }

    private AdminItemManagementResponse describe(CharacterItem item, boolean inUse) {
        return new AdminItemManagementResponse(item.getItemCode(), responses.item(item), true, !inUse,
                inUse ? AdminItemPersistenceService.DELETE_BLOCKED_MESSAGE : null);
    }

    private AdminItemDeletionResponse deleted(Long id, String status, String message) {
        return new AdminItemDeletionResponse(id, true, status, message);
    }
}
