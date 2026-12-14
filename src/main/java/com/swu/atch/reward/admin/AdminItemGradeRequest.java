package com.swu.atch.reward.admin;

import com.swu.atch.reward.domain.ItemGrade;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record AdminItemGradeRequest(
        @NotNull @Schema(description = "변경할 보상 등급. 보유·지급 기록이 없는 경우에만 변경합니다.", example = "A") ItemGrade grade
) { }
