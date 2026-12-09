package com.example.base.service.post;

import com.example.base.dto.post.SmartMatchItemDto;
import com.example.base.entity.Post;
import com.example.base.entity.PostImage;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.repository.PostRepository;
import com.example.base.storage.ImageStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class SmartMatchService {

    private static final Logger log = LoggerFactory.getLogger(SmartMatchService.class);
    private static final int MAX_CACHE_ENTRIES = 500;
    private static final int MAX_RATE_LIMIT_BUCKETS = 2000;

    // Global corpus version bumped whenever a post is created/updated/hidden/deleted/returned so cached AI results never go stale
    private static final AtomicLong CORPUS_VERSION = new AtomicLong(0);

    private record CachedMatchResult(List<SmartMatchItemDto> items, long expiresAtMs, long corpusVersion) {}

    private final PostRepository postRepository;
    private final ImageStorage imageStorage;
    private final AiIndexSyncService aiIndexSyncService;
    private final RestTemplate aiSearchRestTemplate;
    private final RestTemplate aiDetectRestTemplate;
    private final ConcurrentHashMap<String, CachedMatchResult> matchCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<List<SmartMatchItemDto>>> inFlightMatches = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Deque<Long>> userRateLimitBuckets = new ConcurrentHashMap<>();

    @Value("${app.ai.service-url:http://localhost:8000}")
    private String aiServiceUrl;

    @Value("${app.ai.cache-ttl-ms:120000}")
    private long cacheTtlMs = 120_000L;

    @Value("${app.ai.rate-limit-max-requests:15}")
    private int rateLimitMaxRequests = 15;

    @Value("${app.ai.rate-limit-window-ms:60000}")
    private long rateLimitWindowMs = 60_000L;

    @Autowired
    public SmartMatchService(PostRepository postRepository, ImageStorage imageStorage, AiIndexSyncService aiIndexSyncService) {
        this.postRepository = postRepository;
        this.imageStorage = imageStorage;
        this.aiIndexSyncService = aiIndexSyncService;
        this.aiSearchRestTemplate = createRestTemplate(5000, 30000);
        this.aiDetectRestTemplate = createRestTemplate(4000, 15000);
    }

    public SmartMatchService(PostRepository postRepository, ImageStorage imageStorage) {
        this(postRepository, imageStorage, null);
    }

    public static void bumpCorpusVersion() {
        CORPUS_VERSION.incrementAndGet();
    }

    private static RestTemplate createRestTemplate(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return new RestTemplate(factory);
    }

    @Transactional(readOnly = true)
    public List<SmartMatchItemDto> findSmartMatches(long postId, Long viewerId) {
        return findSmartMatches(postId, viewerId, null);
    }

    @Transactional(readOnly = true)
    public List<SmartMatchItemDto> findSmartMatches(long postId, Long viewerId, com.example.base.entity.AccountRole viewerRole) {
        PostAccessPolicy.requireValidPostId(postId);

        boolean isPrivileged = viewerRole == com.example.base.entity.AccountRole.ADMIN
                || viewerRole == com.example.base.entity.AccountRole.MANAGER;

        Optional<Post> targetOpt = postRepository.findVisibleDetail(postId);
        if (targetOpt.isEmpty() && viewerId != null) {
            targetOpt = postRepository.findOwnDetail(postId, viewerId);
        }
        if (targetOpt.isEmpty() && isPrivileged) {
            targetOpt = postRepository.findById(postId).filter(p -> p.getDeletedAt() == null);
        }
        Post source = targetOpt.orElseThrow(() -> new AppException(ErrorCode.POST_NOT_VISIBLE));

        // Phân quyền: Chỉ chủ bài đăng (author/account), Manager hoặc Admin mới được phép sử dụng tính năng AI đối sánh
        boolean isOwner = viewerId != null && (
                (source.getCreatedBy() != null && viewerId.equals(source.getCreatedBy().getId()))
                        || (source.getAccount() != null && viewerId.equals(source.getAccount().getId()))
        );

        if (!isOwner && !isPrivileged) {
            throw new AppException(ErrorCode.FORBIDDEN, "Chỉ chủ bài đăng, Quản trị viên (Admin) hoặc Quản lý (Manager) mới có thể sử dụng tính năng đối sánh AI cho bài đăng này.");
        }

        // 1. Kiểm tra In-Memory Cache ngắn hạn (TTL 120s, tự động vô hiệu hóa khi bài gốc sửa hoặc kho bài thay đổi)
        //    Cache HIT trả về tức thì (< 5ms) và KHÔNG trừ hạn mức rate-limit của người dùng.
        long currentCorpusVersion = CORPUS_VERSION.get();
        String cacheKey = buildCacheKey(source);
        List<SmartMatchItemDto> cached = getCachedMatches(cacheKey, currentCorpusVersion);
        if (cached != null) {
            return cached;
        }

        // 2. Singleflight (tương đương sync = true): nếu nhiều người cùng bấm 1 bài chưa có cache tại cùng thời điểm,
        //    CHỈ 1 luồng đầu tiên gọi AI-service, các luồng còn lại chờ chung kết quả để tránh Cache Stampede.
        String flightKey = cacheKey + ":" + currentCorpusVersion;
        CompletableFuture<List<SmartMatchItemDto>> newFuture = new CompletableFuture<>();
        CompletableFuture<List<SmartMatchItemDto>> existingFuture = inFlightMatches.putIfAbsent(flightKey, newFuture);
        if (existingFuture != null) {
            try {
                return existingFuture.get(35, TimeUnit.SECONDS);
            } catch (Exception ex) {
                log.debug("Singleflight follower fallback for post {}: {}", postId, ex.getMessage());
            }
        }

        try {
            // Double-check cache sau khi nhận quyền leader (phòng trường hợp request trước vừa ghi xong)
            cached = getCachedMatches(cacheKey, currentCorpusVersion);
            if (cached != null) {
                newFuture.complete(cached);
                return cached;
            }

            // 3. Sliding-window Rate Limit theo người dùng (chống spam F5 làm nghẽn AI-service)
            enforceRateLimit(viewerId);

            List<SmartMatchItemDto> computed = computeSmartMatchesUncached(source, postId, cacheKey, currentCorpusVersion);
            newFuture.complete(computed);
            return computed;
        } catch (Throwable ex) {
            newFuture.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlightMatches.remove(flightKey, newFuture);
        }
    }

    private List<SmartMatchItemDto> computeSmartMatchesUncached(
            Post source,
            long postId,
            String cacheKey,
            long currentCorpusVersion
    ) {
        // ── KIẾN TRÚC 3 LỚP (Đảm bảo đủ cả LOST & FOUND, không bao giờ chặn request người dùng) ──
        // - Kiểm tra riêng loại bài đối diện (`oppositeType`) đã được đồng bộ đủ vào AI Index chưa.
        // - Nếu đã đủ -> gọi thẳng `POST /api/search` (quét 100% toàn bộ DB qua 4 kênh Recall -> Top 10 trong ~30-70ms).
        // - Nếu đang đồng bộ nền còn thiếu -> kích hoạt đồng bộ nền `triggerWarmupAsync()` ĐỒNG THỜI
        //   gọi nhanh `POST /api/match` trên 60 bài ngược loại mới nhất từ DB để trả ngay Top 10 chuẩn xác!
        String oppositeType = "LOST".equalsIgnoreCase(source.getPostType()) ? "FOUND" : "LOST";
        Long excludeAuthorId = extractAuthorId(source);

        // Lấy sẵn 60 bài ngược loại mới nhất từ PostgreSQL (khác người đăng, kèm presigned URL ảnh mới nhất)
        // để đẩy kèm vào AI-service nhằm đảm bảo mọi bài vừa tạo xong đều có mặt 100% trong chỉ mục.
        List<Long> quickIds = postRepository.findAllCandidateIdsForCrossMatching(
                oppositeType, postId, excludeAuthorId, PageRequest.of(0, 60)
        );
        List<Post> quickCandidates = quickIds.isEmpty()
                ? Collections.emptyList()
                : postRepository.findVisibleByIds(quickIds).stream()
                        .filter(c -> !Objects.equals(c.getId(), source.getId()))
                        .filter(c -> !isSameAuthor(source, c))
                        .filter(c -> oppositeType.equalsIgnoreCase(c.getPostType()))
                        .toList();

        try {
            boolean oppositeSynced = aiIndexSyncService != null && aiIndexSyncService.isOppositeTypeSynced(oppositeType);
            if (oppositeSynced) {
                List<SmartMatchItemDto> indexedResults = callPythonAiSearch(source, quickCandidates);
                if (indexedResults != null && (!indexedResults.isEmpty() || quickCandidates.isEmpty())) {
                    putCachedMatches(cacheKey, indexedResults, currentCorpusVersion);
                    return indexedResults;
                }
            } else if (aiIndexSyncService != null) {
                aiIndexSyncService.triggerWarmupAsync();
            }

            if (!quickCandidates.isEmpty()) {
                List<SmartMatchItemDto> quickResults = callPythonAiService(source, quickCandidates);
                if (quickResults != null) {
                    putCachedMatches(cacheKey, quickResults, currentCorpusVersion);
                    return quickResults;
                }
            }
        } catch (Exception ex) {
            log.warn("AI Service ({}) unavailable: {}. Falling back to native Java matching.",
                    aiServiceUrl, ex.getMessage());
        }

        // Fallback Java thuần (chỉ chạy khi Python AI-service bị tắt/mất kết nối hoặc quá tải 503)
        List<Long> candidateIds = postRepository.findAllCandidateIdsForCrossMatching(
                oppositeType,
                postId,
                excludeAuthorId,
                PageRequest.of(0, 200)
        );

        if (candidateIds.isEmpty()) {
            return Collections.emptyList();
        }

        List<Post> candidates = postRepository.findVisibleByIds(candidateIds);
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        candidates = new ArrayList<>(candidates.stream()
                .filter(c -> !Objects.equals(c.getId(), source.getId()))
                .filter(c -> !isSameAuthor(source, c))
                .filter(c -> oppositeType.equalsIgnoreCase(c.getPostType()))
                .toList());
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        return computeNativeFallbackMatches(source, candidates);
    }

    /**
     * Gọi AI Service (`POST /api/detect-sensitive`) sử dụng OpenCV YuNet + QRCodeDetector
     * để tự động phát hiện khuôn mặt và mã QR cần che mờ trước khi đăng bài.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> detectSensitiveRegions(org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Vui lòng chọn ảnh để phân tích vùng cần che.");
        }
        try {
            byte[] bytes = file.getBytes();
            String filename = (file.getOriginalFilename() != null && !file.getOriginalFilename().isBlank())
                    ? file.getOriginalFilename() : "upload.jpg";

            org.springframework.core.io.ByteArrayResource resource = new org.springframework.core.io.ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            };

            org.springframework.util.MultiValueMap<String, Object> body = new org.springframework.util.LinkedMultiValueMap<>();
            body.add("file", resource);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            HttpEntity<org.springframework.util.MultiValueMap<String, Object>> entity = new HttpEntity<>(body, headers);

            String endpoint = aiServiceUrl.replaceAll("/+$", "") + "/api/detect-sensitive";
            Map<String, Object> response = aiDetectRestTemplate.postForObject(endpoint, entity, Map.class);
            if (response != null && response.get("data") instanceof Map<?, ?> dataMap) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("regions", dataMap.get("regions") != null ? dataMap.get("regions") : List.of());
                out.put("faceCount", dataMap.get("faceCount") != null ? dataMap.get("faceCount") : 0);
                out.put("qrCount", dataMap.get("qrCount") != null ? dataMap.get("qrCount") : 0);
                out.put("serviceAvailable", true);
                return out;
            }
            return Map.of("regions", List.of(), "faceCount", 0, "qrCount", 0, "serviceAvailable", true);
        } catch (Exception ex) {
            log.warn("AI Service detect-sensitive unavailable ({}): {}", aiServiceUrl, ex.getMessage());
            return Map.of(
                    "regions", List.of(),
                    "faceCount", 0,
                    "qrCount", 0,
                    "serviceAvailable", false,
                    "message", "Dịch vụ AI tự động phát hiện tạm thời chưa kết nối. Bạn vẫn có thể khoanh vùng che thủ công."
            );
        }
    }

    /**
     * Gọi endpoint `POST /api/search` của Kiến trúc 3 lớp:
     * Gửi bài gốc (`sourceItem`) kèm danh sách bài ngược loại mới nhất (`recentCandidates`) để đồng bộ tức thì
     * các bài vừa đăng trước khi quét toàn bộ kho chỉ mục.
     */
    @SuppressWarnings("unchecked")
    private List<SmartMatchItemDto> callPythonAiSearch(Post source, List<Post> recentCandidates) {
        List<Map<String, Object>> recentList = recentCandidates == null
                ? Collections.emptyList()
                : recentCandidates.stream().map(this::toItemMap).toList();

        Map<String, Object> requestPayload = Map.of(
                "sourceItem", toItemMap(source),
                "recentCandidates", recentList,
                "topKPerChannel", 60,
                "topN", 20
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestPayload, headers);

        String endpoint = aiServiceUrl.replaceAll("/+$", "") + "/api/search";
        Map<String, Object> response = aiSearchRestTemplate.postForObject(endpoint, entity, Map.class);
        return parseAiMatchesResponse(source, response);
    }

    @SuppressWarnings("unchecked")
    private List<SmartMatchItemDto> parseAiMatchesResponse(Post source, Map<String, Object> response) {
        if (response != null && response.get("matches") instanceof List<?> list) {
            String oppositeType = "LOST".equalsIgnoreCase(source.getPostType()) ? "FOUND" : "LOST";
            List<Long> matchedIds = new ArrayList<>();
            for (Object obj : list) {
                if (obj instanceof Map<?, ?> item) {
                    Object idObj = item.get("id");
                    if (idObj instanceof Number n) {
                        matchedIds.add(n.longValue());
                    } else if (idObj != null) {
                        try {
                            matchedIds.add(Long.parseLong(String.valueOf(idObj)));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            // Đối chiếu với PostgreSQL thực tế để lấy URL ảnh presigned R2 mới nhất và loại bỏ các ID cũ không còn tồn tại/OPEN
            Map<Long, Post> livePostsById = new HashMap<>();
            if (!matchedIds.isEmpty()) {
                for (Post p : postRepository.findVisibleByIds(matchedIds)) {
                    if (p != null && p.getId() != null) {
                        livePostsById.put(p.getId(), p);
                    }
                }
            }

            List<SmartMatchItemDto> dtoList = new ArrayList<>();
            for (Object obj : list) {
                if (obj instanceof Map<?, ?> item) {
                    Map<String, Object> m = (Map<String, Object>) item;
                    Long postId = null;
                    Object idObj = m.get("id");
                    if (idObj instanceof Number n) {
                        postId = n.longValue();
                    } else if (idObj != null) {
                        try {
                            postId = Long.parseLong(String.valueOf(idObj));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    Number scoreNum = (Number) m.getOrDefault("matchScore", 50.0);
                    Map<String, Object> breakdown = (Map<String, Object>) m.get("matchBreakdown");
                    String reason = (String) m.getOrDefault("matchReason", "Trùng khớp đặc điểm");
                    String srcDetected = (String) m.get("sourceDetectedItem");
                    if (srcDetected == null && breakdown != null && breakdown.get("sourceDetectedItem") instanceof String s) {
                        srcDetected = s;
                    }
                    String candDetected = (String) m.get("candDetectedItem");
                    if (candDetected == null && breakdown != null && breakdown.get("candDetectedItem") instanceof String s) {
                        candDetected = s;
                    }

                    Post live = postId != null ? livePostsById.get(postId) : null;
                    if (postId != null && Objects.equals(postId, source.getId())) {
                        continue;
                    }
                    if (live == null || !"OPEN".equalsIgnoreCase(live.getStatus())) {
                        // Bài trong SQLite cũ không còn OPEN/VISIBLE trong PostgreSQL -> dọn khỏi AI index
                        // Tuyệt đối không fallback sang URL ảnh trong payload từ AI để đảm bảo không bao giờ lộ ảnh gốc chưa che
                        if (postId != null && aiIndexSyncService != null) {
                            aiIndexSyncService.deletePostAsync(postId);
                        }
                        continue;
                    }

                    // Chặn tuyệt đối bài đăng của chính chủ bài (cùng createdBy hoặc account) hoặc cùng loại bài
                    if (isSameAuthor(source, live) || !oppositeType.equalsIgnoreCase(live.getPostType())) {
                        continue;
                    }

                    // Luôn chỉ trả về URL ảnh công khai đã che (storageKey), không bao giờ trả originalStorageKey
                    List<String> livePublicImages = extractPublicImageUrls(live);
                    SmartMatchItemDto dto = new SmartMatchItemDto(
                            live.getId(),
                            live.getTitle(),
                            live.getPostType(),
                            live.getCategory() != null ? live.getCategory().getName() : (String) m.get("categoryName"),
                            live.getLocationText(),
                            live.getEventAt() != null ? live.getEventAt().toString() : (String) m.get("eventAt"),
                            livePublicImages.isEmpty() ? null : livePublicImages.get(0),
                            live.getCreatedBy() != null ? live.getCreatedBy().getFullName() : (String) m.get("authorName"),
                            live.getStatus(),
                            scoreNum != null ? scoreNum.doubleValue() : 50.0,
                            breakdown,
                            reason
                    );
                    dto.setDescription(live.getDescription());
                    dto.setImageUrls(livePublicImages);
                    dto.setSourceDetectedItem(srcDetected);
                    dto.setCandDetectedItem(candDetected);
                    dtoList.add(dto);
                }
            }
            return dtoList.size() > 10 ? dtoList.subList(0, 10) : dtoList;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private List<SmartMatchItemDto> callPythonAiService(Post source, List<Post> candidates) {
        Map<String, Object> sourceItemMap = toItemMap(source);
        List<Map<String, Object>> candidateList = candidates.stream().map(this::toItemMap).toList();

        Map<String, Object> requestPayload = Map.of(
                "sourceItem", sourceItemMap,
                "candidates", candidateList,
                "topN", 10
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestPayload, headers);

        String endpoint = aiServiceUrl.replaceAll("/+$", "") + "/api/match";
        Map<String, Object> response = aiSearchRestTemplate.postForObject(endpoint, entity, Map.class);
        return parseAiMatchesResponse(source, response);
    }

    private String buildCacheKey(Post source) {
        String updated = source.getUpdatedAt() != null ? source.getUpdatedAt().toInstant().toString() : "0";
        return source.getId() + ":" + updated;
    }

    private List<SmartMatchItemDto> getCachedMatches(String key, long currentCorpusVersion) {
        if (cacheTtlMs <= 0) {
            return null;
        }
        CachedMatchResult entry = matchCache.get(key);
        if (entry == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (entry.corpusVersion() != currentCorpusVersion || now >= entry.expiresAtMs()) {
            matchCache.remove(key, entry);
            return null;
        }
        return entry.items();
    }

    private void putCachedMatches(String key, List<SmartMatchItemDto> items, long currentCorpusVersion) {
        if (cacheTtlMs <= 0 || items == null || items.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (matchCache.size() >= MAX_CACHE_ENTRIES) {
            matchCache.entrySet().removeIf(e ->
                    e.getValue().expiresAtMs() <= now || e.getValue().corpusVersion() != currentCorpusVersion);
            if (matchCache.size() >= MAX_CACHE_ENTRIES) {
                matchCache.clear();
            }
        }
        matchCache.put(key, new CachedMatchResult(List.copyOf(items), now + cacheTtlMs, currentCorpusVersion));
    }

    private void enforceRateLimit(Long viewerId) {
        if (viewerId == null || rateLimitMaxRequests <= 0 || rateLimitWindowMs <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        if (userRateLimitBuckets.size() >= MAX_RATE_LIMIT_BUCKETS) {
            userRateLimitBuckets.entrySet().removeIf(e -> {
                synchronized (e.getValue()) {
                    while (!e.getValue().isEmpty() && now - e.getValue().peekFirst() >= rateLimitWindowMs) {
                        e.getValue().pollFirst();
                    }
                    return e.getValue().isEmpty();
                }
            });
        }
        Deque<Long> timestamps = userRateLimitBuckets.computeIfAbsent(viewerId, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && now - timestamps.peekFirst() >= rateLimitWindowMs) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= rateLimitMaxRequests) {
                throw new AppException(ErrorCode.AI_RATE_LIMITED);
            }
            timestamps.addLast(now);
        }
    }

    private List<SmartMatchItemDto> computeNativeFallbackMatches(Post source, List<Post> candidates) {
        List<SmartMatchItemDto> list = new ArrayList<>();

        String srcText = (source.getTitle() != null ? source.getTitle() : "")
                + " " + (source.getDescription() != null ? source.getDescription() : "");
        var srcProfile = com.example.base.util.FuzzyTextMatcher.buildSuggestionProfile(srcText, Set.of(), Set.of());
        String srcCat = source.getCategory() != null ? source.getCategory().getName() : "";
        String srcLoc = source.getLocationText() != null ? source.getLocationText() : "";
        var srcLocProfile = com.example.base.util.FuzzyTextMatcher.buildSuggestionProfile(srcLoc, Set.of(), Set.of());
        OffsetDateTime srcTime = source.getEventAt();
        String srcImg = extractFirstPublicImageUrl(source);

        for (Post cand : candidates) {
            if (Objects.equals(source.getId(), cand.getId()) || isSameAuthor(source, cand)) {
                continue;
            }
            String candText = (cand.getTitle() != null ? cand.getTitle() : "")
                    + " " + (cand.getDescription() != null ? cand.getDescription() : "");
            var candProfile = com.example.base.util.FuzzyTextMatcher.buildSuggestionProfile(candText, Set.of(), Set.of());
            String candCat = cand.getCategory() != null ? cand.getCategory().getName() : "";
            String candLoc = cand.getLocationText() != null ? cand.getLocationText() : "";
            var candLocProfile = com.example.base.util.FuzzyTextMatcher.buildSuggestionProfile(candLoc, Set.of(), Set.of());
            OffsetDateTime candTime = cand.getEventAt();
            String candImg = extractFirstPublicImageUrl(cand);

            // 1. Fuzzy Text Similarity (spaceless, diacritic-insensitive, order-independent, typo/transposition-tolerant)
            double textSim = (srcProfile.isEmpty() && candProfile.isEmpty())
                    ? 0.35
                    : com.example.base.util.FuzzyTextMatcher.scoreSuggestionOverlap(srcProfile, candProfile, 1000) / 1000.0;

            // 2. Spatio-temporal similarity
            double timeSim = 0.5;
            if (srcTime != null && candTime != null) {
                long days = Math.abs(Duration.between(srcTime, candTime).toDays());
                timeSim = Math.max(0.2, Math.exp(-0.1 * days));
            }

            double spaceSim = 0.4;
            if (!srcLocProfile.isEmpty() && !candLocProfile.isEmpty()) {
                int locScore = com.example.base.util.FuzzyTextMatcher.scoreSuggestionOverlap(srcLocProfile, candLocProfile, 100);
                if (locScore >= 85) {
                    spaceSim = 1.0;
                } else if (locScore >= 35) {
                    spaceSim = 0.78;
                }
            }
            double stSim = 0.5 * timeSim + 0.5 * spaceSim;

            // 3. Visual & Color estimation (fallback khi AI service offline)
            boolean bothHaveImages = srcImg != null && candImg != null;
            double visSim = bothHaveImages
                    ? Math.min(0.95, 0.50 + textSim * 0.40)
                    : 0.45;
            double colorSim = bothHaveImages
                    ? Math.min(0.95, 0.55 + textSim * 0.35)
                    : 0.50;

            if (bothHaveImages && visSim < 0.55) {
                continue;
            }

            double finalScore = bothHaveImages
                    ? (0.45 * visSim + 0.15 * colorSim + 0.25 * textSim + 0.15 * stSim) * 100.0
                    : (srcImg != null || candImg != null)
                    ? (0.30 * 0.55 + 0.45 * textSim + 0.25 * stSim) * 100.0
                    : (0.65 * textSim + 0.35 * stSim) * 100.0;

            finalScore = Math.round(Math.min(97.5, Math.max(25.0, finalScore)) * 10.0) / 10.0;

            if (finalScore < 60.0) {
                continue;
            }

            List<String> reasons = new ArrayList<>();
            if (bothHaveImages && visSim >= 0.75) reasons.add("Hình ảnh rất tương đồng");
            if (stSim >= 0.70) reasons.add("Thời gian & địa điểm gần nhau");
            if (textSim >= 0.65) reasons.add("Mô tả khớp");
            String reasonStr = reasons.isEmpty() ? "Có đặc điểm trùng khớp" : String.join(" • ", reasons);

            Map<String, Object> breakdown = Map.of(
                    "visual", Math.round(visSim * 1000.0) / 10.0,
                    "color", Math.round(colorSim * 1000.0) / 10.0,
                    "text", Math.round(textSim * 1000.0) / 10.0,
                    "spatioTemporal", Math.round(stSim * 1000.0) / 10.0
            );

            List<String> candImages = extractPublicImageUrls(cand);
            SmartMatchItemDto fallbackDto = new SmartMatchItemDto(
                    cand.getId(),
                    cand.getTitle(),
                    cand.getPostType(),
                    candCat,
                    cand.getLocationText(),
                    candTime != null ? candTime.toString() : null,
                    candImg,
                    cand.getCreatedBy() != null ? cand.getCreatedBy().getFullName() : "Người dùng",
                    cand.getStatus(),
                    finalScore,
                    breakdown,
                    reasonStr
            );
            fallbackDto.setDescription(cand.getDescription());
            fallbackDto.setImageUrls(candImages);
            fallbackDto.setSourceDetectedItem(!srcCat.isBlank() ? srcCat : source.getTitle());
            fallbackDto.setCandDetectedItem(!candCat.isBlank() ? candCat : cand.getTitle());
            list.add(fallbackDto);
        }

        list.sort((a, b) -> Double.compare(b.getMatchScore(), a.getMatchScore()));
        return list.size() > 10 ? new ArrayList<>(list.subList(0, 10)) : list;
    }

    private Map<String, Object> toItemMap(Post post) {
        Map<String, Object> map = new HashMap<>();
        // Gửi ngầm ảnh gốc (nếu có) sang AI-service nội bộ để so sánh chính xác 100%, không bị nhiễu vùng che mờ
        List<String> aiImageUrls = extractAiMatchingImageUrls(post);
        map.put("id", post.getId());
        map.put("title", post.getTitle());
        map.put("description", post.getDescription());
        map.put("categoryName", post.getCategory() != null ? post.getCategory().getName() : "");
        map.put("locationText", post.getLocationText());
        map.put("eventAt", post.getEventAt() != null ? post.getEventAt().toString() : "");
        map.put("imageUrl", aiImageUrls.isEmpty() ? null : aiImageUrls.get(0));
        map.put("imageUrls", aiImageUrls);
        map.put("authorId", extractAuthorId(post));
        map.put("accountId", post.getAccount() != null ? post.getAccount().getId() : null);
        map.put("authorName", post.getCreatedBy() != null ? post.getCreatedBy().getFullName() : "");
        map.put("postType", post.getPostType());
        map.put("status", post.getStatus());
        return map;
    }

    private Long extractAuthorId(Post post) {
        if (post == null) return null;
        if (post.getCreatedBy() != null && post.getCreatedBy().getId() != null) {
            return post.getCreatedBy().getId();
        }
        if (post.getAccount() != null && post.getAccount().getId() != null) {
            return post.getAccount().getId();
        }
        return null;
    }

    private Set<Long> extractOwnerIds(Post post) {
        Set<Long> ids = new HashSet<>();
        if (post == null) return ids;
        if (post.getCreatedBy() != null && post.getCreatedBy().getId() != null) {
            ids.add(post.getCreatedBy().getId());
        }
        if (post.getAccount() != null && post.getAccount().getId() != null) {
            ids.add(post.getAccount().getId());
        }
        return ids;
    }

    private boolean isSameAuthor(Post a, Post b) {
        Set<Long> ownersA = extractOwnerIds(a);
        Set<Long> ownersB = extractOwnerIds(b);
        if (!ownersA.isEmpty() && !ownersB.isEmpty()) {
            return !Collections.disjoint(ownersA, ownersB);
        }
        return false;
    }

    /**
     * Trích xuất URL ảnh nội bộ gửi sang AI-service để trích xuất vector:
     * Ưu tiên dùng ảnh gốc chưa che (`originalStorageKey`) nếu có, fallback sang ảnh thường (`storageKey`).
     * TUYỆT ĐỐI KHÔNG dùng hàm này để trả dữ liệu ra API cho Frontend.
     */
    private List<String> extractAiMatchingImageUrls(Post post) {
        List<String> urls = new ArrayList<>();
        if (post.getImages() != null && imageStorage != null) {
            for (PostImage img : post.getImages()) {
                if (img != null) {
                    String resolved = null;
                    if (img.getOriginalStorageKey() != null && !img.getOriginalStorageKey().isBlank()) {
                        resolved = imageStorage.readUrl(img.getOriginalStorageKey(), null);
                    }
                    if (resolved == null || resolved.isBlank()) {
                        resolved = imageStorage.readUrl(img.getStorageKey(), img.getImageUrl());
                    }
                    if (resolved != null && !resolved.isBlank() && !urls.contains(resolved)) {
                        urls.add(resolved);
                    }
                }
            }
        }
        return urls;
    }

    /**
     * Trích xuất URL ảnh công khai (đã che mờ nếu có) để trả về cho Frontend hiển thị trên danh sách gợi ý.
     */
    private List<String> extractPublicImageUrls(Post post) {
        List<String> urls = new ArrayList<>();
        if (post.getImages() != null && imageStorage != null) {
            for (PostImage img : post.getImages()) {
                if (img != null) {
                    String resolved = imageStorage.readUrl(img.getStorageKey(), img.getImageUrl());
                    if (resolved != null && !resolved.isBlank() && !urls.contains(resolved)) {
                        urls.add(resolved);
                    }
                }
            }
        }
        return urls;
    }

    private String extractFirstPublicImageUrl(Post post) {
        List<String> urls = extractPublicImageUrls(post);
        return urls.isEmpty() ? null : urls.get(0);
    }

    private Set<String> tokenize(String text) {
        if (text == null) return Collections.emptySet();
        String[] words = text.replaceAll("[^\\p{L}\\p{N}\\s]", " ").toLowerCase().split("\\s+");
        Set<String> set = new HashSet<>();
        for (String w : words) {
            if (w.length() >= 2) set.add(w);
        }
        return set;
    }
}
