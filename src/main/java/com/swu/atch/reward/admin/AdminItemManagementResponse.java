package com.swu.atch.reward.admin;

import com.swu.atch.reward.dto.response.CharacterItemResponse;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "운영진 목록과 수정 결과입니다. 삭제 가능 여부는 요청을 처리할 때 다시 확인합니다.")
public record AdminItemManagementResponse(
        @Schema(description = "등록 코드. 이전 방식으로 등록한 아이템은 null입니다.", nullable = true) String itemCode,
        CharacterItemResponse item,
        @Schema(description = "운영진의 등급 수정 가능 여부입니다. 보유·지급 기록과 관계없이 true입니다.") boolean gradeEditable,
        @Schema(description = "보유·지급 기록이 없어 완전 삭제가 가능한지 여부") boolean deletable,
        @Schema(description = "삭제할 수 없는 이유입니다. 삭제할 수 있으면 null입니다.", nullable = true) String modificationBlockedReason
) { }
