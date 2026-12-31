package com.swu.atch.guestbook;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/guestbook")
@RequiredArgsConstructor
@Tag(name = "10. 전시 방명록", description = "졸업 전시 기간에 남긴 방명록을 로그인 없이 조회할 수 있습니다. 신규 작성은 종료되었습니다.")
public class GuestbookController {
    private final GuestbookService service;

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
}
