package com.swu.atch.reward.admin;

import java.util.List;

public record AdminItemPageResponse(List<AdminItemManagementResponse> items, int page, int size,
        long totalElements, boolean hasNext) { }
