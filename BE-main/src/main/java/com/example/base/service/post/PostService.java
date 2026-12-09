package com.example.base.service.post;

import com.example.base.dto.post.CategoryDto;
import com.example.base.dto.post.PostDetailDto;
import com.example.base.dto.post.PostPageDto;
import com.example.base.dto.post.PostSummaryDto;
import com.example.base.dto.post.PostSearchFilter;
import com.example.base.dto.post.OfficeReceiptDto;
import com.example.base.dto.post.TextSuggestionDto;
import com.example.base.entity.AccountRole;
import com.example.base.entity.Post;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.mapper.PostMapper;
import com.example.base.repository.CategoryRepository;
import com.example.base.repository.PostRepository;
import com.example.base.repository.ItemReceiptRepository;
import com.example.base.repository.ClaimRepository;
import com.example.base.storage.ImageStorage;
import com.example.base.util.FuzzyTextMatcher;
import com.example.base.util.FuzzyTextMatcher.SuggestionProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class PostService {
    private final PostRepository posts;
    private final PostMapper mapper;
    private final CategoryRepository categories;
    private final ItemReceiptRepository receipts;
    private final ClaimRepository claims;
    private final com.example.base.service.office.P2pHandoverLock handoverLock;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ImageStorage imageStorage;

    private static final Set<String> UNICODE_STOP_WORDS = Set.of(
            "mất", "rơi", "nhặt", "được", "tìm", "đồ", "vật", "ở", "tại", "gần", "khu", "vực",
            "của", "một", "chiếc", "cái", "bị", "có", "và", "với", "trong", "trên", "dưới",
            "cần", "xin", "lại", "hôm", "nay", "qua", "lúc", "ngày", "mình", "em", "chị",
            "bạn", "đã", "đang", "cho", "để", "quên", "bỏ", "ai", "thấy", "nhờ", "giúp", "liên", "hệ"
    );
    private static final Set<String> ASCII_STOP_WORDS = Set.of(
            "mat", "nhat", "duoc", "tim", "cua", "mot", "chiec", "cai", "va", "voi",
            "trong", "tren", "duoi", "xin", "hom", "nay", "ngay", "minh", "ban", "dang",
            "cho", "quen", "nho", "giup"
    );

    @Transactional(readOnly = true)
    public List<CategoryDto> getActiveCategories() {
        return categories.findByActiveTrueOrderByNameAscCategoryIdAsc().stream()
                .map(category -> new CategoryDto(category.getCategoryId(), category.getName()))
                .toList();
    }

    /** UC13: only VISIBLE posts that have not been soft-deleted. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PostPageDto listVisible(int page, int size) {
        return listVisible(page, size, PostSearchFilter.empty());
    }

    /** UC13/21: both LOST and FOUND are visible by default; filters never include unpublished posts. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PostPageDto listVisible(int page, int size, PostSearchFilter filter) {
        if (page < 1 || size < 1 || size > 100) {
            throw new AppException(ErrorCode.POST_PAGINATION_INVALID);
        }

        // Page the IDs first; fetching a collection of images directly would break DB pagination.
        var pageable = PageRequest.of(page - 1, size);
        var pageOfIds = filter.isEmpty() ? posts.findVisibleIds(pageable)
                : posts.searchVisibleIds(filter.keyword(), filter.categoryId(), filter.postType(),
                        filter.location(), filter.fromTime(), filter.untilTime(), pageable);
        Map<Long, Post> postsById = new HashMap<>();
        if (!pageOfIds.isEmpty()) {
            for (Post post : posts.findVisibleByIds(pageOfIds.getContent())) {
                postsById.put(post.getId(), post);
            }
        }

        List<PostSummaryDto> content = new ArrayList<>();
        Map<Long, OfficeReceiptDto> officeReceipts = new HashMap<>();
        if (!pageOfIds.isEmpty()) {
            for (var receipt : receipts.findPublicIntakes(pageOfIds.getContent())) {
                officeReceipts.put(receipt.getPostId(), OfficeReceiptDto.from(receipt));
            }
        }
        for (Long postId : pageOfIds.getContent()) {
            content.add(mapper.toSummary(postsById.get(postId), officeReceipts.get(postId)));
        }
        return new PostPageDto(content, page, size, pageOfIds.getTotalElements(),
                pageOfIds.getTotalPages(), pageOfIds.isFirst(), pageOfIds.isLast());
    }

    /** UC14: others see VISIBLE posts; the owner can also review their own unpublished post. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PostDetailDto getDetailForViewer(long postId, Long viewerId) {
        return getDetailForViewer(postId, viewerId, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PostDetailDto getDetailForViewer(long postId, Long viewerId, com.example.base.entity.AccountRole viewerRole) {
        PostAccessPolicy.requireValidPostId(postId);
        var result = posts.findVisibleDetail(postId);
        if (result.isEmpty() && viewerId != null) {
            result = posts.findOwnDetail(postId, viewerId);
        }
        Post post = result.orElseThrow(() -> new AppException(ErrorCode.POST_NOT_VISIBLE));
        var officeReceipt = receipts.findPublicIntakes(List.of(postId)).stream().findFirst()
                .map(OfficeReceiptDto::from).orElse(null);
        boolean canRequestHandover = viewerId != null && viewerId.equals(post.getAccount().getId())
                // DaiHV integration: active claims move with the item on physical receipt.
                && post.canRequestOfficeHandover() && !receipts.existsByPostId(postId)
                && !handoverLock.locked(postId);
        return mapper.toDetail(post, viewerId, viewerRole, officeReceipt, canRequestHandover);
    }

    /**
     * Gợi ý bài đăng nhặt đồ (FOUND) tương tự KHÔNG dùng AI cho bài báo mất (LOST):
     * đối chiếu Unicode có dấu + fallback không dấu trên Danh mục, Tiêu đề, Mô tả, Địa điểm và Thời gian.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<TextSuggestionDto> findTextSuggestions(long postId, Long viewerId, AccountRole viewerRole) {
        PostAccessPolicy.requireValidPostId(postId);
        boolean isStaffOrAdmin = viewerRole == AccountRole.ADMIN
                || viewerRole == AccountRole.MANAGER
                || viewerRole == AccountRole.APPROVER;

        var result = posts.findVisibleDetail(postId);
        if (result.isEmpty() && viewerId != null) {
            result = posts.findOwnDetail(postId, viewerId);
        }
        if (result.isEmpty() && isStaffOrAdmin) {
            result = posts.findById(postId).filter(p -> p.getDeletedAt() == null);
        }
        Post source = result.orElseThrow(() -> new AppException(ErrorCode.POST_NOT_VISIBLE));

        boolean isOwner = viewerId != null && (
                (source.getAccount() != null && viewerId.equals(source.getAccount().getId()))
                        || (source.getCreatedBy() != null && viewerId.equals(source.getCreatedBy().getId()))
        );
        if (!isOwner && !isStaffOrAdmin) {
            throw new AppException(ErrorCode.FORBIDDEN, "Chỉ chủ bài đăng mới được xem danh sách gợi ý của bài viết này.");
        }

        // Chỉ gợi ý cho bài báo mất đồ (LOST) để tìm các bài nhặt được (FOUND), đảm bảo đúng luồng xác minh chủ sở hữu
        if (!"LOST".equalsIgnoreCase(source.getPostType())) {
            return List.of();
        }

        Long sourceAuthorId = source.getCreatedBy() != null ? source.getCreatedBy().getId() : null;
        Long sourceAccountId = source.getAccount() != null ? source.getAccount().getId() : null;

        List<Long> candidateIds = posts.findAllCandidateIdsForCrossMatching(
                "FOUND", postId, sourceAuthorId, PageRequest.of(0, 1500)
        );
        if (candidateIds.isEmpty()) {
            return List.of();
        }

        List<Post> candidates = posts.findVisibleByIds(candidateIds);
        if (candidates.isEmpty()) {
            return List.of();
        }

        Long sourceCatId = source.getCategory() != null ? source.getCategory().getCategoryId() : null;
        SuggestionProfile srcTitle = buildTextProfile(source.getTitle());
        SuggestionProfile srcContent = buildTextProfile(joinText(source.getTitle(), source.getDescription()));
        SuggestionProfile srcLocation = buildTextProfile(source.getLocationText());
        OffsetDateTime sourceEventAt = source.getEventAt();
        OffsetDateTime sourceCreatedAt = source.getCreatedAt();

        List<TextSuggestionDto> suggestions = new ArrayList<>();
        for (Post cand : candidates) {
            if (Objects.equals(cand.getId(), source.getId())) continue;
            if (!"FOUND".equalsIgnoreCase(cand.getPostType())) continue;
            if (sourceAccountId != null && cand.getAccount() != null && sourceAccountId.equals(cand.getAccount().getId())) continue;
            if (sourceAuthorId != null && cand.getCreatedBy() != null && sourceAuthorId.equals(cand.getCreatedBy().getId())) continue;

            List<String> reasons = new ArrayList<>();
            int score = 0;

            // 1. Danh mục (Category) - tối đa 30 điểm
            Long candCatId = cand.getCategory() != null ? cand.getCategory().getCategoryId() : null;
            boolean sameCategory = sourceCatId != null && sourceCatId.equals(candCatId);
            if (sameCategory) {
                score += 30;
                reasons.add("Cùng danh mục");
            }

            // 2. Nội dung gần đúng (Tiêu đề + Mô tả: bỏ khoảng trắng, không dấu, chuỗi con, không phụ thuộc thứ tự, lỗi chính tả & đảo ký tự)
            SuggestionProfile candTitle = buildTextProfile(cand.getTitle());
            SuggestionProfile candContent = buildTextProfile(joinText(cand.getTitle(), cand.getDescription()));
            int titleScore = FuzzyTextMatcher.scoreSuggestionOverlap(srcTitle, candTitle, 28);
            int titleInCandContent = FuzzyTextMatcher.scoreSuggestionOverlap(srcTitle, candContent, 30);
            int fullContentScore = FuzzyTextMatcher.scoreSuggestionOverlap(srcContent, candContent, 36);
            int contentScore = Math.min(40, Math.max(Math.max(titleScore, titleInCandContent),
                    fullContentScore + (titleScore >= 12 ? 6 : 0)));
            if (contentScore >= 8) {
                score += contentScore;
                reasons.add(titleScore >= 14 ? "Trùng tên đồ vật" : "Khớp mô tả");
            }

            // 3. Địa điểm / khu vực (locationText) - tối đa 15 điểm
            SuggestionProfile candLocation = buildTextProfile(cand.getLocationText());
            int locationScore = FuzzyTextMatcher.scoreSuggestionOverlap(srcLocation, candLocation, 15);
            if (locationScore >= 7) {
                score += locationScore;
                reasons.add("Gần khu vực");
            }

            // 4. Mốc thời gian (eventAt) - tối đa 15 điểm
            int timeScore = 0;
            OffsetDateTime candEventAt = cand.getEventAt();
            if (sourceEventAt != null && candEventAt != null) {
                long diffHours = Duration.between(sourceEventAt, candEventAt).toHours();
                long absHours = Math.abs(diffHours);
                // Bỏ qua điểm thời gian nếu đồ nhặt trước lúc mất quá 7 ngày
                if (diffHours >= -168) {
                    if (absHours <= 24) {
                        timeScore = 15;
                        reasons.add("Cùng ngày");
                    } else if (absHours <= 72) {
                        timeScore = 12;
                        reasons.add("Trong 3 ngày");
                    } else if (absHours <= 168) {
                        timeScore = 8;
                        reasons.add("Trong 7 ngày");
                    } else if (absHours <= 720) {
                        timeScore = 4;
                    }
                }
            }
            score += timeScore;

            // Điều kiện liên quan:
            // - Khác danh mục: chỉ cần nội dung (tiêu đề/mô tả) khớp rõ ràng (>= 18 điểm) là giữ lại, không bị loại oan vì thiếu 30 điểm danh mục
            // - Cùng danh mục: cần có ít nhất 1 tín hiệu phụ (nội dung / khu vực / thời gian) và tổng điểm >= 35
            boolean strongContentMatch = contentScore >= 18;
            boolean sameCategoryMatch = sameCategory && (contentScore >= 8 || locationScore >= 7 || timeScore >= 8) && score >= 35;
            if (!strongContentMatch && !sameCategoryMatch) {
                continue;
            }

            String thumb = null;
            if (!cand.getImages().isEmpty()) {
                var firstImg = cand.getImages().getFirst();
                thumb = imageStorage != null
                        ? imageStorage.readUrl(firstImg.getStorageKey(), firstImg.getImageUrl())
                        : firstImg.getImageUrl();
            }
            boolean isNewer = sourceCreatedAt != null && cand.getCreatedAt() != null
                    && cand.getCreatedAt().isAfter(sourceCreatedAt);

            suggestions.add(new TextSuggestionDto(
                    cand.getId(),
                    cand.getPostType(),
                    cand.getTitle(),
                    candCatId,
                    cand.getCategory() != null ? cand.getCategory().getName() : null,
                    cand.getLocationText(),
                    cand.getEventAt(),
                    cand.getCreatedAt(),
                    thumb,
                    cand.getCreatedBy() != null ? cand.getCreatedBy().getFullName() : "Thành viên",
                    Math.min(100, score),
                    reasons,
                    isNewer
            ));
        }

        suggestions.sort(Comparator
                .comparingInt(TextSuggestionDto::matchScore).reversed()
                .thenComparing(TextSuggestionDto::newer, Comparator.reverseOrder())
                .thenComparing(TextSuggestionDto::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));

        return suggestions.size() > 12 ? suggestions.subList(0, 12) : suggestions;
    }

    private static String joinText(String first, String second) {
        if (first == null || first.isBlank()) return second == null ? "" : second;
        if (second == null || second.isBlank()) return first;
        return first + " " + second;
    }

    private static SuggestionProfile buildTextProfile(String raw) {
        return FuzzyTextMatcher.buildSuggestionProfile(raw, UNICODE_STOP_WORDS, ASCII_STOP_WORDS);
    }
}
