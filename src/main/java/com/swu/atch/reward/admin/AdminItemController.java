package com.swu.atch.reward.admin;

import com.swu.atch.common.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/character-items")
@RequiredArgsConstructor
@Tag(name = "09. [운영진] 아이템 관리", description = "운영진 등록 화면에서 호출합니다. /admin/login에서 운영진 계정으로 로그인한 브라우저 세션과 쓰기 요청의 CSRF 토큰이 필요합니다.")
@SecurityScheme(name = "adminSession", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.COOKIE, paramName = "ATCH_ADMIN_SESSION")
@SecurityRequirement(name = "adminSession")
@ApiResponse(responseCode = "401", description = "운영진 로그인 세션이 없거나 만료됨", content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "403", description = "운영진 권한이 없거나 CSRF 토큰이 누락·만료됨", content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
public class AdminItemController {
    private final AdminItemRegistrationService registration;
    private final AdminItemManagementService management;

    @GetMapping
    @Operation(summary = "[운영진 화면] 등록된 아이템 목록", description = "최근 등록순으로 조회합니다. 이름·등급·이미지는 모든 아이템에서 수정할 수 있습니다. 삭제 버튼은 deletable과 modificationBlockedReason을 사용합니다. 이미지 교체 요청의 expectedAssetKey에는 item.assetKey를 보냅니다.")
    public AdminItemPageResponse list(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return management.list(page, size);
    }

    @PatchMapping(value = "/{itemId}/name", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "[운영진 화면] 아이템 이름 수정", description = """
            본문 예시 {"name":"요리사 모자"}. 기존 보유·지급 여부와 관계없이 앱에 표시할 이름을 바꿉니다.
            이름은 공백만 입력할 수 없으며 최대 100자입니다. 앞뒤 공백은 정리해서 저장합니다.
            운영진 세션과 X-CSRF-TOKEN이 필요합니다.
            """)
    @ApiResponse(responseCode = "200", description = "저장한 이름과 현재 아이템 정보")
    @ApiResponse(responseCode = "400", description = "잘못된 ID 또는 이름 누락·길이·형식 오류")
    @ApiResponse(responseCode = "404", description = "없거나 이미 삭제한 아이템")
    @ApiResponse(responseCode = "503", description = "DB 또는 잠금 오류")
    public AdminItemManagementResponse rename(@Parameter(hidden = true) @AuthenticationPrincipal AdminPrincipal principal,
            @PathVariable Long itemId, @Valid @RequestBody AdminItemNameRequest request,
            @RequestHeader(name = "X-CSRF-TOKEN", required = false) @Parameter(description = "/admin/csrf의 token") String csrf) {
        return management.rename(principal, itemId, request.name());
    }

    @PatchMapping(value = "/{itemId}/grade", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "[운영진 화면] 아이템 보상 등급 수정", description = """
            본문 예시 {"grade":"A"}. 이미 지급한 아이템도 현재 등급을 바꿀 수 있습니다.
            새 등급은 카탈로그·보유 목록과 이후 지급에 적용합니다. 과거 보상 이력의 rewardGrade는 지급 당시 등급을 유지합니다.
            동일 등급을 다시 보내면 현재 아이템 정보를 반환합니다. 운영진 세션과 X-CSRF-TOKEN이 필요합니다.
            """)
    @ApiResponse(responseCode = "200", description = "현재 등급과 수정·삭제 가능 여부")
    @ApiResponse(responseCode = "400", description = "잘못된 ID 또는 필수 등급 누락·허용하지 않는 등급")
    @ApiResponse(responseCode = "404", description = "없거나 이미 삭제한 아이템")
    @ApiResponse(responseCode = "503", description = "DB 또는 잠금 오류. 목록을 확인하고 같은 요청으로 재시도")
    public AdminItemManagementResponse changeGrade(@Parameter(hidden = true) @AuthenticationPrincipal AdminPrincipal principal,
            @PathVariable Long itemId, @Valid @RequestBody AdminItemGradeRequest request,
            @RequestHeader(name = "X-CSRF-TOKEN", required = false) @Parameter(description = "/admin/csrf의 token") String csrf) {
        return management.changeGrade(principal, itemId, request.grade());
    }

    @PutMapping(value = "/{itemId}/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "[운영진 화면] 아이템 이미지 교체", description = """
            multipart/form-data로 file과 expectedAssetKey를 보냅니다. expectedAssetKey는 목록에서 확인한 item.assetKey입니다.
            PNG·JPEG 파일 한 장을 받습니다. 최대 2MB이며 가로·세로는 각각 4096px까지입니다.
            새 파일이 저장된 뒤 같은 아이템 ID에 새 이미지 경로를 반영합니다. 응답의 item.assetUrl을 갱신해 사용합니다.
            그사이 다른 이미지가 저장되면 409 ITEM_IMAGE_CHANGED를 반환합니다. 목록에서 현재 이미지를 확인한 뒤 다시 선택합니다.
            이전 URL을 사용 중인 클라이언트를 위해 기존 파일을 보존합니다. 운영진 세션과 X-CSRF-TOKEN이 필요합니다.
            """)
    @ApiResponse(responseCode = "200", description = "새 이미지 주소와 현재 아이템 정보")
    @ApiResponse(responseCode = "400", description = "잘못된 ID, 이미지 형식·크기 또는 현재 이미지 키 누락")
    @ApiResponse(responseCode = "404", description = "없거나 이미 삭제한 아이템")
    @ApiResponse(responseCode = "409", description = "목록 조회 이후 다른 이미지가 먼저 저장됨")
    @ApiResponse(responseCode = "413", description = "multipart 요청 용량 초과")
    @ApiResponse(responseCode = "503", description = "이미지 저장소 또는 DB 장애. 목록에서 현재 이미지 확인 필요")
    public AdminItemManagementResponse replaceImage(@Parameter(hidden = true) @AuthenticationPrincipal AdminPrincipal principal,
            @PathVariable Long itemId,
            @RequestPart("file") MultipartFile file,
            @RequestPart("expectedAssetKey") @NotBlank @Size(max = 500) String expectedAssetKey,
            @RequestHeader(name = "X-CSRF-TOKEN", required = false) @Parameter(description = "/admin/csrf의 token") String csrf) {
        return management.replaceImage(principal, itemId, expectedAssetKey, file);
    }

    @PatchMapping(value = "/{itemId}/active", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "[운영진 화면] 아이템 지급 중지·재개", description = """
            본문 예시 {"active":false}. false는 신규 지급 중지, true는 신규 지급 재개입니다.
            기존 보유·장착·지급 내역은 보존합니다. 비활성 아이템은 미보유 사용자의 카탈로그·상세에서 제외합니다.
            같은 상태로 재전송해도 같은 결과를 반환합니다. 이미 확정된 정산은 재지급하지 않습니다.
            정산과 동시에 요청하면 먼저 잠금을 획득한 트랜잭션 순서로 처리하며, 이미 완료된 지급을 취소하지 않습니다.
            운영진 세션과 X-CSRF-TOKEN이 필요합니다.
            """)
    @ApiResponse(responseCode = "200", description = "현재 지급 상태와 수정·삭제 가능 여부")
    @ApiResponse(responseCode = "400", description = "잘못된 ID 또는 active 누락·null")
    @ApiResponse(responseCode = "404", description = "없거나 이미 삭제한 아이템")
    @ApiResponse(responseCode = "503", description = "DB 또는 잠금 오류. 목록을 확인하고 같은 요청으로 재시도")
    public AdminItemManagementResponse changeActive(@Parameter(hidden = true) @AuthenticationPrincipal AdminPrincipal principal,
            @PathVariable Long itemId, @Valid @RequestBody AdminItemActiveRequest request,
            @RequestHeader(name = "X-CSRF-TOKEN", required = false) @Parameter(description = "/admin/csrf의 token") String csrf) {
        return management.changeActive(principal, itemId, request.active());
    }

    @DeleteMapping("/{itemId}")
    @Operation(summary = "[운영진 화면] 미사용 아이템 완전 삭제", description = """
            보유·지급 기록이 없는 아이템만 DB에서 완전 삭제합니다. 기록이 있으면 409 ITEM_IN_USE이며 지급 중지를 사용합니다.
            DB 삭제가 확정된 뒤 아이템이 참조하던 운영진 업로드 이미지를 정리합니다. 공유 이미지와 기존 앱 자산은 보존합니다.
            200의 deleted=true는 DB 삭제 확정입니다. imageCleanupStatus=PENDING이면 이미지 정리가 남았으며 서버 로그의 키로 별도 정리합니다. 자동 재시도는 하지 않습니다.
            DB와 S3 삭제는 하나의 트랜잭션이 아니며, DB 커밋이 불명확하면 이미지 삭제를 시도하지 않습니다.
            삭제 후 동일 ID를 다시 요청하면 404입니다. 운영진 세션과 X-CSRF-TOKEN이 필요합니다.
            """)
    @ApiResponse(responseCode = "200", description = "DB 삭제 확정과 이미지 정리 결과")
    @ApiResponse(responseCode = "400", description = "잘못된 아이템 ID")
    @ApiResponse(responseCode = "404", description = "없거나 이미 삭제한 아이템")
    @ApiResponse(responseCode = "409", description = "보유·지급 기록이 있어 삭제 불가")
    @ApiResponse(responseCode = "503", description = "DB 또는 잠금 오류. 이미지를 보존하며 목록에서 DB 삭제 여부 확인 필요")
    public AdminItemDeletionResponse delete(@Parameter(hidden = true) @AuthenticationPrincipal AdminPrincipal principal,
            @PathVariable Long itemId,
            @RequestHeader(name = "X-CSRF-TOKEN", required = false) @Parameter(description = "/admin/csrf의 token") String csrf) {
        return management.delete(principal, itemId);
    }

    @PostMapping(value = "/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "[운영진 화면] 이미지·아이템 일괄 등록", description = """
            multipart/form-data의 metadata에는 application/json 파일 파트, files에는 이미지 파일 목록을 보냅니다.
            - metadata 예시 {"items":[{"itemCode":"chef-hat","name":"요리사 모자","grade":"A","category":"ACCESSORY","fileIndex":0}]}
            - PNG·JPEG만 지원하며 한 장당 2MB, 가로·세로 각각 4096px, 한 묶음 1~20개·파일 합계 20MB입니다.
            - 같은 itemCode와 현재 아이템의 이름·등급·카테고리·이미지가 같으면 기존 결과를 반환합니다.
            - 같은 코드를 다른 내용으로 보내면 409입니다. 묶음의 DB 저장은 함께 성공하거나 함께 취소합니다.
            - 이미지 업로드 후 DB 저장을 완료합니다. 장애 후에는 새 코드를 만들지 않고 같은 항목으로 재시도합니다.
            - 등록 성공 응답의 items[].item.assetUrl에 서버가 생성한 이미지 주소를 반환합니다. 운영진이 URL을 직접 입력하지 않습니다.
            - 앱은 GET /api/v1/character/items/catalog의 items[].item.assetUrl을 받아 이미지를 표시합니다. 주소를 수동으로 복사하거나 앱에 하드코딩할 필요가 없습니다.
            - /admin/csrf 응답의 token을 X-CSRF-TOKEN 헤더에 넣습니다. 운영진 화면은 이를 자동 처리합니다.
            """)
    @ApiResponse(responseCode = "200", description = "입력 순서의 등록 결과 또는 동일 요청의 기존 결과")
    @ApiResponse(responseCode = "400", description = "입력값·파일 수·이미지 형식·크기 오류")
    @ApiResponse(responseCode = "409", description = "같은 등록 코드가 다른 내용으로 사용 중")
    @ApiResponse(responseCode = "413", description = "multipart 요청 용량 초과")
    @ApiResponse(responseCode = "503", description = "이미지 저장소 또는 DB 장애. 같은 항목으로 재시도")
    public AdminItemBatchResponse register(@Parameter(hidden = true) @AuthenticationPrincipal AdminPrincipal principal,
            @RequestHeader(name = "X-CSRF-TOKEN", required = false) @Parameter(description = "/admin/csrf에서 받은 CSRF token") String csrf,
            @Valid @RequestPart("metadata") AdminItemBatchRequest metadata,
            @RequestPart("files") List<MultipartFile> files) {
        return registration.register(principal, metadata, files);
    }
}
