package com.swu.atch.reward.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AdminItemNameRequest(
        @NotBlank @Size(max = 100)
        @Schema(description = "앱에 표시할 새 이름입니다. 앞뒤 공백을 정리한 뒤 저장합니다.", example = "요리사 모자")
        String name
) { }
