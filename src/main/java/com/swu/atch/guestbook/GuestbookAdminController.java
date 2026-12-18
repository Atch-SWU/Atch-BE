package com.swu.atch.guestbook;

import com.swu.atch.reward.admin.AdminPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/admin/guestbook")
@RequiredArgsConstructor
@Tag(name = "11. [운영진] 방명록 관리", description = "운영진 로그인과 변경 시 CSRF 토큰이 필요합니다.")
@SecurityRequirement(name = "adminSession")
public class GuestbookAdminController {
    private final GuestbookService service;

    @GetMapping
    @Operation(summary = "운영진 화면에서 방명록 목록 조회")
    public GuestbookService.Gallery gallery(@RequestParam(defaultValue = "0") int page) {
        return service.page(page);
    }

    @GetMapping(value = "/{id}/image", produces = MediaType.IMAGE_PNG_VALUE)
    @Operation(summary = "운영진 화면에서 손글씨 조회")
    public byte[] image(@PathVariable long id) {
        return service.image(id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "갤러리에서 메모를 내리고 이미지 삭제")
    public void delete(@Parameter(hidden = true) @AuthenticationPrincipal AdminPrincipal admin, @PathVariable long id) {
        service.delete(admin, id);
    }

    @GetMapping(value = "/export", produces = "application/zip")
    @Operation(summary = "삭제되지 않은 손글씨 PNG 전체 ZIP 다운로드")
    public void export(HttpServletResponse response) throws IOException {
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"atch-guestbook.zip\"");
        service.export(response.getOutputStream());
    }
}
