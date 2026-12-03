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
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class PostService {
    private final PostRepository posts;
    private final PostMapper mapper;
    private final CategoryRepository categories;
    private final ItemReceiptRepository receipts;
    private final ClaimRepository claims;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ImageStorage imageStorage;

    private static final Pattern DIACRITICS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Set<String> STOP_WORDS = Set.of(
            "mat", "roi", "nhat", "duoc", "tim", "do", "vat", "o", "tai", "gan", "khu", "vuc",
            "cua", "mot", "chiec", "cai", "bi", "co", "va", "voi", "trong", "tren", "duoi",
            "can", "xin", "lai", "hom", "nay", "qua", "sang", "chieu", "toi", "luc", "ngay",
            "minh", "em", "anh", "chi", "ban", "da", "dang", "cho", "de", "quen", "bo"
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
                && post.canRequestOfficeHandover() && !receipts.existsByPostId(postId);
        return mapper.toDetail(post, viewerId, viewerRole, officeReceipt, canRequestHandover);
    }

    /**
     * Gợi ý bài đăng tương tự KHÔNG dùng AI: đối chiếu thuần text theo Danh mục, Tiêu đề và Mốc thời gian.
     * Dành cho chủ sở hữu bài đăng (và Admin/Manager/Staff) xem ngay sau khi đăng hoặc các lần xem lại sau đó.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<TextSuggestionDto> findTextSuggestions(long postId, Long viewerId, AccountRole viewerRole) {
        PostAccessPolicy.requireValidPostId(postId);
        var result = posts.findVisibleDetail(postId);
        if (result.isEmpty() && viewerId != null) {
            result = posts.findOwnDetail(postId, viewerId);
        }
        Post source = result.orElseThrow(() -> new AppException(ErrorCode.POST_NOT_VISIBLE));

        boolean isOwner = viewerId != null && (
                (source.getAccount() != null && viewerId.equals(source.getAccount().getId()))
                        || (source.getCreatedBy() != null && viewerId.equals(source.getCreatedBy().getId()))
        );
        boolean isStaffOrAdmin = viewerRole == AccountRole.ADMIN
                || viewerRole == AccountRole.MANAGER
                || viewerRole == AccountRole.APPROVER;
        if (!isOwner && !isStaffOrAdmin) {
            throw new AppException(ErrorCode.FORBIDDEN, "Chỉ chủ bài đăng mới được xem danh sách gợi ý của bài viết này.");
        }

        String oppositeType = "LOST".equalsIgnoreCase(source.getPostType()) ? "FOUND" : "LOST";
        Long sourceAuthorId = source.getCreatedBy() != null ? source.getCreatedBy().getId() : null;
        Long sourceAccountId = source.getAccount() != null ? source.getAccount().getId() : null;

        List<Long> candidateIds = posts.findAllCandidateIdsForCrossMatching(
                oppositeType, postId, sourceAuthorId, PageRequest.of(0, 300)
        );
        if (candidateIds.isEmpty()) {
            return List.of();
        }

        List<Post> candidates = posts.findVisibleByIds(candidateIds);
        if (candidates.isEmpty()) {
            return List.of();
        }

        Long sourceCatId = source.getCategory() != null ? source.getCategory().getCategoryId() : null;
        String sourceTitleNorm = normalizeVietnamese(source.getTitle());
        Set<String> sourceTokens = extractKeywords(sourceTitleNorm);
        OffsetDateTime sourceEventAt = source.getEventAt();
        OffsetDateTime sourceCreatedAt = source.getCreatedAt();
        boolean sourceIsLost = "LOST".equalsIgnoreCase(source.getPostType());

        List<TextSuggestionDto> suggestions = new ArrayList<>();
        for (Post cand : candidates) {
            if (Objects.equals(cand.getId(), source.getId())) continue;
            if (sourceAccountId != null && cand.getAccount() != null && sourceAccountId.equals(cand.getAccount().getId())) continue;
            if (sourceAuthorId != null && cand.getCreatedBy() != null && sourceAuthorId.equals(cand.getCreatedBy().getId())) continue;

            List<String> reasons = new ArrayList<>();
            int score = 0;

            // 1. Tiêu chí Danh mục (Category) - tối đa 35 điểm
            Long candCatId = cand.getCategory() != null ? cand.getCategory().getCategoryId() : null;
            boolean sameCategory = sourceCatId != null && sourceCatId.equals(candCatId);
            if (sameCategory) {
                score += 35;
                reasons.add("Cùng danh mục");
            }

            // 2. Tiêu chí Tiêu đề (Title) - tối đa 45 điểm
            String candTitleNorm = normalizeVietnamese(cand.getTitle());
            Set<String> candTokens = extractKeywords(candTitleNorm);
            int titleScore = computeTitleSimilarityScore(sourceTitleNorm, candTitleNorm, sourceTokens, candTokens);
            if (titleScore > 0) {
                score += titleScore;
                reasons.add("Khớp tiêu đề");
            }

            // Phải cùng danh mục HOẶC có từ khóa khớp tiêu đề mới coi là liên quan
            if (!sameCategory && titleScore < 18) {
                continue;
            }

            // 3. Tiêu chí Mốc thời gian (eventAt) - tối đa 20 điểm
            OffsetDateTime candEventAt = cand.getEventAt();
            if (sourceEventAt != null && candEventAt != null) {
                long diffHours = Duration.between(sourceEventAt, candEventAt).toHours();
                long absHours = Math.abs(diffHours);
                // Nếu bài LOST mà bài FOUND nhặt trước lúc mất quá 7 ngày thì không tính điểm thời gian
                boolean impossibleOrder = (sourceIsLost && diffHours < -168) || (!sourceIsLost && diffHours > 168);
                if (!impossibleOrder) {
                    if (absHours <= 24) {
                        score += 20;
                        reasons.add("Trong vòng 24 giờ");
                    } else if (absHours <= 72) {
                        score += 15;
                        reasons.add("Trong vòng 3 ngày");
                    } else if (absHours <= 168) {
                        score += 10;
                        reasons.add("Trong vòng 7 ngày");
                    } else if (absHours <= 720) {
                        score += 5;
                        reasons.add("Trong vòng 30 ngày");
                    }
                }
            }

            // Ngưỡng tối thiểu để đảm bảo gợi ý có chất lượng (ví dụ: cùng danh mục + có khớp tiêu đề/thời gian gần)
            if (score < 40) {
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

        return suggestions.size() > 8 ? suggestions.subList(0, 8) : suggestions;
    }

    private static String normalizeVietnamese(String input) {
        if (input == null || input.isBlank()) return "";
        String lower = input.toLowerCase(Locale.ROOT).replace('đ', 'd');
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String stripped = DIACRITICS.matcher(decomposed).replaceAll("");
        return NON_ALNUM.matcher(stripped).replaceAll(" ").trim();
    }

    private static Set<String> extractKeywords(String normalizedText) {
        Set<String> tokens = new LinkedHashSet<>();
        if (normalizedText == null || normalizedText.isBlank()) return tokens;
        for (String token : normalizedText.split("\\s+")) {
            if (token.length() >= 2 && !STOP_WORDS.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static int computeTitleSimilarityScore(String srcNorm, String candNorm,
                                                   Set<String> srcTokens, Set<String> candTokens) {
        if (srcNorm.isEmpty() || candNorm.isEmpty()) return 0;
        if (srcNorm.equals(candNorm)) return 45;

        int shared = 0;
        for (String t : srcTokens) {
            if (candTokens.contains(t) || (t.length() >= 4 && candNorm.contains(t))) {
                shared++;
            }
        }
        if (shared == 0) return 0;

        int minSize = Math.max(1, Math.min(srcTokens.size(), candTokens.size()));
        int unionSize = Math.max(1, srcTokens.size() + candTokens.size() - shared);
        double overlap = (double) shared / minSize;
        double jaccard = (double) shared / unionSize;
        double combined = 0.65 * overlap + 0.35 * jaccard;

        int score = (int) Math.round(combined * 45.0);
        if (candNorm.contains(srcNorm) || srcNorm.contains(candNorm)) {
            score = Math.max(score, 36);
        }
        return Math.min(45, Math.max(shared >= 1 ? 15 : 0, score));
    }
}
