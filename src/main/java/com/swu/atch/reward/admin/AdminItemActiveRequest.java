package com.swu.atch.reward.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record AdminItemActiveRequest(
        @NotNull @Schema(description = "true는 신규 지급 재개, false는 신규 지급 중지입니다. 기존 보유·장착은 유지합니다.", example = "false") Boolean active
) { }
