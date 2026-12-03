package com.example.base.controller.post;

import com.example.base.dto.ApiResponse;
import com.example.base.dto.post.CategoryDto;
import com.example.base.dto.post.CreateLostPostRequest;
import com.example.base.dto.post.CreateFoundPostRequest;
import com.example.base.dto.post.PrivateIdentifiersDto;
import com.example.base.dto.post.SmartMatchItemDto;
import com.example.base.service.post.PostPrivateIdentifiersService;
import com.example.base.dto.post.CreatedPostDto;
import com.example.base.dto.post.PostDetailDto;
import com.example.base.dto.post.PostPageDto;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.service.post.PostService;
import com.example.base.service.post.PostCreationService;
import com.example.base.service.post.SmartMatchService;
import com.example.base.security.CustomUserDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import com.example.base.dto.post.PostSearchFilter;

@RestController
@RequestMapping("/api/posts")
@Tag(
        name = "04. Posts (Lost & Found) - Bài đăng & AI Smart Matching",
        description = "Tìm kiếm/Lọc bài đăng công khai, Xem chi tiết, Đăng tin Lost/Found, Dấu hiệu nhận dạng riêng tư và Đối sánh thông minh Multimodal AI"
)
public class PostController {
    private final PostService posts;
    private final PostCreationService creation;
    private final PostPrivateIdentifiersService privateIdentifiers;
    private final SmartMatchService smartMatchService;

    public PostController(PostService posts,
                          PostCreationService creation,
                          PostPrivateIdentifiersService privateIdentifiers,
                          SmartMatchService smartMatchService) {
        this.posts = posts;
        this.creation = creation;
        this.privateIdentifiers = privateIdentifiers;
        this.smartMatchService = smartMatchService;
    }

    @GetMapping
    @Operation(
            summary = "[4.1] UC13/21: Tra cứu & lọc danh sách bài đăng LOST / FOUND công khai (VISIBLE)",
            description = "Lọc theo keyword, categoryId, postType (LOST/FOUND), location; timeRange=24H/7D hoặc CUSTOM với fromDate/toDate (yyyy-MM-dd). Trang bắt đầu từ 1."
    )
    public ResponseEntity<ApiResponse<PostPageDto>> list(
            @RequestParam(defaultValue = "1") String page,
            @RequestParam(defaultValue = "12") String size,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "") String categoryId,
            @RequestParam(defaultValue = "") String postType,
            @RequestParam(defaultValue = "") String location,
            @RequestParam(defaultValue = "") String fromDate,
            @RequestParam(defaultValue = "") String toDate,
            @RequestParam(defaultValue = "") String timeRange) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.ok(posts.listVisible(Integer.parseInt(page),
                            Integer.parseInt(size), PostSearchFilter.parse(keyword, categoryId, postType,
                                    location, fromDate, toDate, timeRange))));
        } catch (NumberFormatException ex) {
            throw new AppException(ErrorCode.POST_PAGINATION_FORMAT_INVALID);
        }
    }

    @GetMapping("/categories")
    @Operation(
            summary = "[4.2] Lấy danh sách danh mục đang hoạt động (is_active = true) để đăng bài",
            description = "Trả về các danh mục đang kích hoạt cho form Đăng tin và Bộ lọc tìm kiếm."
    )
    public ApiResponse<List<CategoryDto>> categories() {
        return ApiResponse.ok(posts.getActiveCategories());
    }

    @PostMapping(value = "/lost", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('USER', 'APPROVER', 'MANAGER', 'ADMIN')")
    @Operation(
            summary = "[4.3] UC15: Đăng bài báo mất đồ (LOST) kèm 1–5 ảnh minh họa (hỗ trợ che ảnh)",
            description = "Phần data là JSON; images là 1–5 ảnh hiển thị công khai (đã che mờ nếu người dùng chọn che); originalImages + originalImageIndexes là ảnh gốc chỉ dành cho Chủ bài / Manager / Office / Admin."
    )
    public ResponseEntity<ApiResponse<CreatedPostDto>> createLost(
            @Parameter(description = "Dữ liệu bài đăng Lost dạng JSON") @Valid @RequestPart("data") CreateLostPostRequest request,
            @Parameter(description = "Danh sách file ảnh đính kèm (1-5 file, tối đa 5MB/file)") @RequestPart(value = "images", required = false) List<MultipartFile> images,
            @Parameter(description = "Danh sách ảnh gốc chưa che (tùy chọn)") @RequestPart(value = "originalImages", required = false) List<MultipartFile> originalImages,
            @Parameter(description = "Vị trí index của các ảnh đã che (VD: 0,2)") @RequestPart(value = "originalImageIndexes", required = false) String originalImageIndexes,
            @Parameter(hidden = true) @AuthenticationPrincipal CustomUserDetails user) {
        return ResponseEntity.status(201).body(ApiResponse.ok("Đăng bài thành công",
                creation.createLost(request, images, originalImages, originalImageIndexes, user)));
    }

    @PostMapping(value = "/found", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('USER', 'APPROVER', 'MANAGER', 'ADMIN')")
    @Operation(
            summary = "[4.4] UC16: Đăng bài nhặt được đồ (FOUND - P2P) kèm 1–5 ảnh (hỗ trợ che ảnh)",
            description = "Đăng bài nhặt được đồ (custody_mode = P2P); hỗ trợ lưu ảnh gốc riêng nếu người dùng che mờ thông tin nhạy cảm."
    )
    public ResponseEntity<ApiResponse<CreatedPostDto>> createFound(
            @Parameter(description = "Dữ liệu bài đăng Found dạng JSON") @Valid @RequestPart("data") CreateFoundPostRequest request,
            @Parameter(description = "Danh sách file ảnh đính kèm (1-5 file, tối đa 5MB/file)") @RequestPart(value = "images", required = false) List<MultipartFile> images,
            @Parameter(description = "Danh sách ảnh gốc chưa che (tùy chọn)") @RequestPart(value = "originalImages", required = false) List<MultipartFile> originalImages,
            @Parameter(description = "Vị trí index của các ảnh đã che (VD: 0,2)") @RequestPart(value = "originalImageIndexes", required = false) String originalImageIndexes,
            @Parameter(hidden = true) @AuthenticationPrincipal CustomUserDetails user) {
        return ResponseEntity.status(201).body(ApiResponse.ok("Đăng bài thành công",
                creation.createFound(request, images, originalImages, originalImageIndexes, user)));
    }

    @PostMapping(value = "/detect-sensitive", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('USER', 'APPROVER', 'MANAGER', 'ADMIN')")
    @Operation(
            summary = "[4.9] AI Tự động phát hiện vùng nhạy cảm (Khuôn mặt & Mã QR) để gợi ý che mờ",
            description = "Gửi ảnh sang AI Service (OpenCV YuNet + QRCodeDetector) trả về tọa độ chuẩn hóa các vùng khuôn mặt và mã QR cần che."
    )
    public ResponseEntity<ApiResponse<java.util.Map<String, Object>>> detectSensitive(
            @RequestPart("file") MultipartFile file) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok("Đã phân tích vùng nhạy cảm",
                        smartMatchService.detectSensitiveRegions(file)));
    }

    @GetMapping("/{id}")
    @Operation(
            summary = "[4.5] UC14: Xem chi tiết bài đăng đang hiển thị theo ID",
            description = "Yêu cầu đăng nhập. Chỉ Chủ bài đăng, Manager, Nhân viên văn phòng và Admin mới nhận được URL ảnh gốc chưa che."
    )
    public ResponseEntity<ApiResponse<PostDetailDto>> detail(
            @PathVariable String id,
            @Parameter(hidden = true) @AuthenticationPrincipal CustomUserDetails user) {
        long postId;
        try {
            postId = Long.parseLong(id);
        } catch (NumberFormatException ex) {
            throw new AppException(ErrorCode.POST_ID_FORMAT_INVALID);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(
                        posts.getDetailForViewer(postId, user == null ? null : user.getId(), user == null ? null : user.getRole())));
    }

    @GetMapping("/{id}/private-identifiers")
    @Operation(
            summary = "[4.6] UC17: Chủ bài đọc dấu hiệu nhận dạng riêng tư (Private Identifiers)",
            description = "Chỉ chủ sở hữu bài đăng mới được đọc dấu hiệu nhận dạng riêng tư để đối chiếu khi duyệt Claim."
    )
    public ResponseEntity<ApiResponse<PrivateIdentifiersDto>> readPrivateIdentifiers(
            @PathVariable long id,
            @Parameter(hidden = true) @AuthenticationPrincipal CustomUserDetails user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(privateIdentifiers.read(id, user)));
    }

    @PutMapping("/{id}/private-identifiers")
    @Operation(
            summary = "[4.7] UC17: Chủ bài thêm / cập nhật dấu hiệu nhận dạng riêng tư",
            description = "Chủ bài cập nhật dấu hiệu nhận dạng bí mật; truyền chuỗi rỗng để xóa."
    )
    public ResponseEntity<ApiResponse<Void>> updatePrivateIdentifiers(
            @PathVariable long id,
            @Valid @RequestBody PrivateIdentifiersDto request,
            @Parameter(hidden = true) @AuthenticationPrincipal CustomUserDetails user) {
        privateIdentifiers.update(id, request, user);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok("Đã lưu dấu hiệu nhận dạng riêng tư", null));
    }

    @GetMapping("/{id}/text-suggestions")
    @PreAuthorize("hasAnyRole('USER', 'APPROVER', 'MANAGER', 'ADMIN')")
    @Operation(
            summary = "[4.10] Gợi ý bài đăng tương tự thuần Text (Danh mục + Tiêu đề + Mốc thời gian, không dùng AI)",
            description = "Dành cho chủ sở hữu bài đăng xem ngay sau khi đăng hoặc kiểm tra các bài đăng mới gần giống về danh mục, tiêu đề và mốc thời gian."
    )
    public ResponseEntity<ApiResponse<List<com.example.base.dto.post.TextSuggestionDto>>> getTextSuggestions(
            @PathVariable long id,
            @Parameter(hidden = true) @AuthenticationPrincipal CustomUserDetails user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok("Đã tải danh sách gợi ý theo nội dung",
                        posts.findTextSuggestions(id, user == null ? null : user.getId(), user == null ? null : user.getRole())));
    }

    @GetMapping("/{id}/smart-matches")
    @Operation(
            summary = "[4.8] UC21/AI: Đối sánh thông minh Multimodal AI giữa bài LOST và các bài FOUND",
            description = "Chỉ dành cho chủ sở hữu bài viết, MANAGER và ADMIN. Kết hợp AI Service (YOLOv8 + ViT/CLIP + HSV Color + Spatio-Temporal) và Java Fallback Matching."
    )
    public ResponseEntity<ApiResponse<List<SmartMatchItemDto>>> getSmartMatches(
            @PathVariable long id,
            @Parameter(hidden = true) @AuthenticationPrincipal CustomUserDetails user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok("Đã đối sánh thành công",
                        smartMatchService.findSmartMatches(id, user == null ? null : user.getId(), user == null ? null : user.getRole())));
    }
}
