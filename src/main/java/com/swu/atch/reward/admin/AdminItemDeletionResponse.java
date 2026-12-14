package com.swu.atch.reward.admin;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "DB 삭제가 확정된 결과. 이미지 정리 실패와 DB 삭제 실패를 구분합니다.")
public record AdminItemDeletionResponse(
        Long itemId,
        @Schema(description = "DB에서 아이템 삭제가 확정되었는지 여부") boolean deleted,
        @Schema(description = "DELETED: S3 삭제 완료, RETAINED_SHARED: 다른 아이템이 참조하여 보존, NOT_MANAGED: 운영진 업로드 파일이 아니므로 보존, PENDING: 정리 실패. PENDING은 서버 로그의 키로 별도 정리하며 자동 재시도하지 않습니다.",
                allowableValues = {"DELETED", "RETAINED_SHARED", "NOT_MANAGED", "PENDING"}) String imageCleanupStatus,
        String message
) { }
