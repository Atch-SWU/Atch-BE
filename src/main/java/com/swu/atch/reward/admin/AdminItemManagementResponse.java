package com.swu.atch.reward.admin;

import com.swu.atch.reward.dto.response.CharacterItemResponse;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "운영진 목록·수정 결과. 버튼 상태는 조회 시점 기준이며 쓰기 요청에서 다시 검사합니다.")
public record AdminItemManagementResponse(
        @Schema(description = "등록 코드. 이전 방식으로 등록한 아이템은 null입니다.", nullable = true) String itemCode,
        CharacterItemResponse item,
        @Schema(description = "보유·지급 기록이 없어 등급 변경이 가능한지 여부") boolean gradeEditable,
        @Schema(description = "보유·지급 기록이 없어 완전 삭제가 가능한지 여부") boolean deletable,
        @Schema(description = "등급 변경·삭제 불가 사유. 가능한 경우 null입니다.", nullable = true) String modificationBlockedReason
) { }
