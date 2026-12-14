package com.swu.atch.reward.admin;

import com.swu.atch.reward.domain.ItemGrade;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record AdminItemGradeRequest(
        @NotNull @Schema(description = "앞으로 지급 후보를 고를 때 적용할 현재 등급입니다. B·A·S 중 하나를 보냅니다.", example = "A") ItemGrade grade
) { }
