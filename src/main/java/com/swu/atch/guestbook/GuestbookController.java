package com.swu.atch.guestbook;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/guestbook")
@RequiredArgsConstructor
@Tag(name = "10. 전시 방명록", description = "로그인 없이 작성하고 조회할 수 있습니다. 삭제는 운영진 페이지에서만 가능합니다.")
public class GuestbookController {
    private final GuestbookService service;
    private final GuestbookInk ink;

    @GetMapping
    @Operation(summary = "공개 갤러리를 최신순으로 6개씩 조회")
    public GuestbookService.Gallery gallery(@RequestParam(defaultValue = "0") int page) {
        return service.page(page);
    }

    @GetMapping(value = "/{id}/image", produces = MediaType.IMAGE_PNG_VALUE)
    @Operation(summary = "공개된 손글씨 PNG 조회")
    public ResponseEntity<byte[]> image(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.image(id));
    }

    @PostMapping(consumes = MediaType.IMAGE_PNG_VALUE)
    @Operation(summary = "손글씨 저장", description = "X-Guestbook-Browser는 브라우저에서 만든 임의의 UUID입니다. 브라우저별 최근 60초간 최대 5개까지 저장합니다. 1161×1039 투명 PNG, 최대 1MB. 재전송 시 동일한 X-Request-Id를 사용합니다.")
    @ApiResponse(responseCode = "200", description = "저장된 방명록", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "429", description = "최근 60초간 5개 저장 완료. Retry-After 헤더로 다시 저장하기까지 남은 초를 알려 줍니다.")
    public GuestbookService.Note save(@RequestHeader("X-Guestbook-Browser") UUID browserId,
            @RequestHeader("X-Request-Id") UUID requestId, HttpServletRequest request) throws IOException {
        return service.save(browserId, requestId, ink.normalize(request.getInputStream()));
    }
}
