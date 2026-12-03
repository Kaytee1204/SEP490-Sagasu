package com.example.base.service.post;

import com.example.base.dto.post.CreateFoundPostRequest;
import com.example.base.dto.post.CreateLostPostRequest;
import com.example.base.dto.post.CreatedPostDto;
import com.example.base.entity.Post;
import com.example.base.entity.PostImage;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.repository.AccountRepository;
import com.example.base.repository.CategoryRepository;
import com.example.base.repository.PostRepository;
import com.example.base.security.CustomUserDetails;
import com.example.base.service.report.SubmissionRestrictions;
import com.example.base.storage.ImageStorage;
import com.example.base.storage.ImageValidator;
import com.example.base.storage.ImageValidator.ValidatedImage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PostCreationService {
    private final PostRepository posts;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final CategoryRepository categories;
    private final AccountRepository accounts;
    private final ImageStorage storage;
    private final ImageValidator validator;
    private final PlatformTransactionManager transactionManager;
    private final SubmissionRestrictions restrictions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AiIndexSyncService aiIndexSyncService;

    /** UC15: a Lost post always uses P2P. */
    public CreatedPostDto createLost(CreateLostPostRequest request, List<MultipartFile> files, CustomUserDetails user) {
        return createLost(request, files, null, null, user);
    }

    public CreatedPostDto createLost(CreateLostPostRequest request, List<MultipartFile> files,
                                     List<MultipartFile> originalFiles, String originalImageIndexes,
                                     CustomUserDetails user) {
        PostDraft draft = new PostDraft("LOST", request.title(), request.description(), request.categoryId(),
                request.locationText(), request.eventAt(), request.privateIdentifiers(), request.requestId());
        return create(draft, files, originalFiles, originalImageIndexes, user);
    }

    /** UC16: every new Found post starts in P2P; office handover is requested after publication. */
    public CreatedPostDto createFound(CreateFoundPostRequest request, List<MultipartFile> files, CustomUserDetails user) {
        return createFound(request, files, null, null, user);
    }

    public CreatedPostDto createFound(CreateFoundPostRequest request, List<MultipartFile> files,
                                      List<MultipartFile> originalFiles, String originalImageIndexes,
                                      CustomUserDetails user) {
        PostHandoverPolicy.validateCreation(request.custodyMode(), request.handoverRequestedAt());
        PostDraft draft = new PostDraft("FOUND", request.title(), request.description(), request.categoryId(),
                request.locationText(), request.eventAt(), request.privateIdentifiers(), request.requestId());
        return create(draft, files, originalFiles, originalImageIndexes, user);
    }

    private CreatedPostDto create(PostDraft draft, List<MultipartFile> files,
                                  List<MultipartFile> originalFiles, String originalImageIndexes,
                                  CustomUserDetails user) {
        long authorId = PostAccessPolicy.requireAuthor(user);
        if (draft.requestId() != null) {
            var existing = findRequest(authorId, draft.requestId());
            if (existing != null) return existing;
        }
        restrictions.checkAvailable(authorId, SubmissionRestrictions.Action.POST);
        if (!categories.existsByCategoryIdAndActiveTrue(draft.categoryId())) {
            throw new AppException(ErrorCode.POST_CATEGORY_UNAVAILABLE);
        }
        List<ValidatedImage> images = validator.validate(files);
        if (images.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Vui lòng tải lên ít nhất 1 hình ảnh cho bài đăng.");
        }
        java.util.Map<Integer, ValidatedImage> originalByIndex = parseOriginalImages(originalFiles, originalImageIndexes, images.size());
        List<String> uploadedKeys = new ArrayList<>();
        List<String> cleanupKeys = new ArrayList<>();
        java.util.Map<Integer, String> originalKeysByIndex = new java.util.HashMap<>();

        try {
            // Do not hold database locks while waiting for R2 uploads.
            uploadImages(authorId, images, uploadedKeys, cleanupKeys);
            uploadOriginalImages(authorId, originalByIndex, originalKeysByIndex, cleanupKeys);
            var reused = new boolean[]{false};
            var result = new TransactionTemplate(transactionManager).execute(transaction -> {
                if (draft.requestId() != null) {
                    jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))",
                            rs -> { }, authorId + ":" + draft.requestId());
                    var existing = findRequest(authorId, draft.requestId());
                    if (existing != null) { reused[0] = true; return existing; }
                }
                restrictions.requireAvailableForSubmission(authorId, SubmissionRestrictions.Action.POST);
                var saved = savePost(draft, authorId, images, uploadedKeys, originalKeysByIndex);
                if (draft.requestId() != null) jdbc.update(
                        "insert into post_creation_request(account_id, request_id, post_id) values (?, ?, ?)",
                        authorId, draft.requestId(), saved.id());
                return saved;
            });
            if (reused[0]) {
                deleteUploadedImages(cleanupKeys);
            } else if (result != null && aiIndexSyncService != null) {
                aiIndexSyncService.syncPostByIdAsync(result.id());
            }
            return result;
        } catch (RuntimeException ex) {
            deleteUploadedImages(cleanupKeys);
            throw ex;
        }
    }

    private CreatedPostDto savePost(PostDraft draft, long authorId, List<ValidatedImage> images,
                                   List<String> uploadedKeys, java.util.Map<Integer, String> originalKeysByIndex) {
        // Re-read role/status after uploads: use the current database account, not client data.
        var author = accounts.findActiveAccountForPostCreation(authorId)
                .orElseThrow(() -> new AppException(ErrorCode.FORBIDDEN));
        var category = categories.findActiveForPostCreation(draft.categoryId())
                .orElseThrow(() -> new AppException(ErrorCode.POST_CATEGORY_UNAVAILABLE));

        Post post;
        if ("FOUND".equals(draft.postType())) {
            post = Post.found(author, category, draft.title().trim(), draft.description().trim(),
                    draft.locationText().trim(), draft.eventAt(), "P2P", null);
        } else {
            post = Post.lost(author, category, draft.title().trim(), draft.description().trim(),
                    draft.locationText().trim(), draft.eventAt());
        }
        post.updatePrivateIdentifiers(draft.privateIdentifiers());
        attachImages(post, images, uploadedKeys, originalKeysByIndex);
        posts.saveAndFlush(post);
        return new CreatedPostDto(post.getId(), post.getPostType(), post.getStatus(), post.getModerationStatus());
    }

    private java.util.Map<Integer, ValidatedImage> parseOriginalImages(
            List<MultipartFile> originalFiles, String originalImageIndexes, int totalImages) {
        java.util.Map<Integer, ValidatedImage> map = new java.util.HashMap<>();
        if (originalFiles == null || originalFiles.isEmpty()) {
            return map;
        }
        List<ValidatedImage> validatedOriginals = validator.validate(originalFiles);
        if (validatedOriginals.isEmpty()) {
            return map;
        }
        List<Integer> indexes = new ArrayList<>();
        if (originalImageIndexes != null && !originalImageIndexes.isBlank()) {
            for (String token : originalImageIndexes.split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) {
                    try {
                        indexes.add(Integer.parseInt(trimmed));
                    } catch (NumberFormatException ignored) {
                        // Bỏ qua index không hợp lệ
                    }
                }
            }
        }
        for (int i = 0; i < validatedOriginals.size(); i++) {
            int targetIdx = i < indexes.size() ? indexes.get(i) : i;
            if (targetIdx >= 0 && targetIdx < totalImages) {
                map.put(targetIdx, validatedOriginals.get(i));
            }
        }
        return map;
    }

    private CreatedPostDto findRequest(long authorId, UUID requestId) {
        return jdbc.query("select p.post_id, p.post_type, p.status, p.moderation_status "
                        + "from post_creation_request r join post p on p.post_id=r.post_id "
                        + "where r.account_id=? and r.request_id=?",
                (rs, row) -> new CreatedPostDto(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)),
                authorId, requestId).stream().findFirst().orElse(null);
    }

    private void uploadImages(long authorId, List<ValidatedImage> images, List<String> uploadedKeys, List<String> cleanupKeys) {
        for (ValidatedImage image : images) {
            String key = "posts/" + authorId + "/" + UUID.randomUUID() + "." + image.extension();
            uploadedKeys.add(key); // Include uncertain PUTs so they can be cleaned on failure.
            cleanupKeys.add(key);
            storage.put(key, image.bytes(), image.mime());
        }
    }

    private void uploadOriginalImages(long authorId, java.util.Map<Integer, ValidatedImage> originals,
                                      java.util.Map<Integer, String> originalKeysByIndex, List<String> cleanupKeys) {
        for (var entry : originals.entrySet()) {
            ValidatedImage image = entry.getValue();
            String key = "posts/originals/" + authorId + "/" + UUID.randomUUID() + "." + image.extension();
            originalKeysByIndex.put(entry.getKey(), key);
            cleanupKeys.add(key);
            storage.put(key, image.bytes(), image.mime());
        }
    }

    private void attachImages(Post post, List<ValidatedImage> images, List<String> uploadedKeys,
                              java.util.Map<Integer, String> originalKeysByIndex) {
        for (int index = 0; index < images.size(); index++) {
            ValidatedImage image = images.get(index);
            post.addImage(new PostImage(uploadedKeys.get(index), originalKeysByIndex.get(index), index,
                    image.mime(), image.bytes().length, image.width(), image.height(), image.hash()));
        }
    }

    private void deleteUploadedImages(List<String> keys) {
        for (String key : keys) {
            try {
                storage.delete(key);
            } catch (RuntimeException ex) {
                log.error("Failed to clean up newly uploaded image {}", key);
            }
        }
    }

    /** Common internal input for Lost/Found; never used as a public response. */
    private record PostDraft(String postType, String title, String description, Long categoryId,
                             String locationText, OffsetDateTime eventAt, String privateIdentifiers, UUID requestId) {}
}
