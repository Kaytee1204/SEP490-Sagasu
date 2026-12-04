package com.example.base.service.approver;

import com.example.base.dto.PageResponse;
import com.example.base.dto.receipt.*;
import com.example.base.entity.*;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.repository.*;
import com.example.base.security.CustomUserDetails;
import com.example.base.mapper.ReceiptMapper;
import com.example.base.service.receipt.ReceiptLocationService;
import com.example.base.service.post.ReceiptPostPublisher;
import com.example.base.storage.ImageStorage;
import com.example.base.storage.ImageValidator;
import com.example.base.storage.ImageValidator.ValidatedImage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
@Slf4j
public class ApproverIntakeService {
    private final ItemReceiptRepository receipts;
    private final CategoryRepository categories;
    private final ImageStorage storage;
    private final ImageValidator validator;
    private final PlatformTransactionManager transactionManager;
    private final EntityManager entityManager;
    private final ReceiptLocationService locations;
    private final ReceiptMapper mapper;
    private final ReceiptPostPublisher publisher;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<ReceiptSummaryDto> list(int page, int size, String keyword, String filter, CustomUserDetails user) {
        long owner = approverId(user);
        String kw = keyword == null ? "" : keyword.strip();
        if (page < 1 || size < 1 || size > 100 || kw.length() > 200 || !Set.of("ALL", "DRAFT", "SUBMITTED", "IN_STORAGE", "RETURNED", "REJECTED").contains(filter)) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Bộ lọc hoặc phân trang không hợp lệ");
        }
        var ids = receipts.findIntakeIds(owner, kw, filter, PageRequest.of(page - 1, size));
        var byId = ids.isEmpty() ? Map.<Long, ItemReceipt>of() : receipts.findQueueDetails(ids.getContent()).stream()
                .collect(Collectors.toMap(ItemReceipt::getId, r -> r));
        var items = ids.stream().map(id -> summary(byId.get(id))).toList();
        return new PageResponse<>(items, page, size, ids.getTotalElements(), ids.getTotalPages(), ids.isFirst(), ids.isLast());
    }

    @Transactional(readOnly = true)
    public ReceiptDto detail(long id, CustomUserDetails user) {
        long owner = approverId(user);
        ItemReceipt receipt = findReceipt(id);
        if ("ACCEPTED".equals(receipt.getReviewStatus())
                && Set.of("IN_STORAGE", "RETURNED").contains(receipt.getStatus())) {
            return dto(receipt);
        }
        return dto(requireOwner(receipt, owner));
    }

    public ReceiptDto create(SaveReceiptRequest request, List<MultipartFile> files, CustomUserDetails user) {
        return create(request, files, null, null, user);
    }

    public ReceiptDto create(SaveReceiptRequest request, List<MultipartFile> files, List<MultipartFile> originalFiles,
                             List<Integer> originalImageIndexes, CustomUserDetails user) {
        long owner = approverId(user);
        if (!request.keptImageIds().isEmpty()) throw invalidImages();
        validateInput(request);
        List<ValidatedImage> images = validator.validate(files);
        requireImageCount(images.size());
        var originals = validateOriginals(originalFiles, originalImageIndexes, images.size());
        List<String> keys = new ArrayList<>();
        try {
            var uploaded = upload(owner, images, originals, keys);
            return new TransactionTemplate(transactionManager).execute(tx -> {
                Account account = activeApprover(owner);
                ItemReceipt receipt = ItemReceipt.walkInDraft("REC-" + UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT), account);
                editFields(receipt, request);
                attach(receipt, images, uploaded, 0);
                receipts.saveAndFlush(receipt);
                entityManager.refresh(receipt);
                return dto(receipt);
            });
        } catch (RuntimeException ex) { cleanup(keys); throw ex; }
    }

    public ReceiptDto update(long id, SaveReceiptRequest request, List<MultipartFile> files, CustomUserDetails user) {
        return update(id, request, files, null, null, user);
    }

    public ReceiptDto update(long id, SaveReceiptRequest request, List<MultipartFile> files, List<MultipartFile> originalFiles,
                             List<Integer> originalImageIndexes, CustomUserDetails user) {
        long owner = approverId(user);
        validateInput(request);
        List<ValidatedImage> images = validator.validate(files);
        requireImageCount(request.keptImageIds().size() + images.size());
        var originals = validateOriginals(originalFiles, originalImageIndexes, images.size());
        // Short preflight avoids uploading files for an already invalid/stale request.
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            ItemReceipt current = owned(id, owner);
            requireDraft(current);
            requireCurrent(current, request.expectedUpdatedAt());
            validateKept(current, request.keptImageIds());
        });
        List<String> keys = new ArrayList<>();
        Saved saved;
        try {
            var uploaded = upload(owner, images, originals, keys);
            saved = new TransactionTemplate(transactionManager).execute(tx -> {
                activeApprover(owner);
                ItemReceipt receipt = lock(id, owner);
                requireDraft(receipt);
                requireCurrent(receipt, request.expectedUpdatedAt());
                validateKept(receipt, request.keptImageIds());
                List<String> removed = receipt.getImages().stream().filter(i -> !request.keptImageIds().contains(i.getId()))
                        .flatMap(i -> Stream.of(i.getStorageKey(), i.getOriginalStorageKey()))
                        .filter(Objects::nonNull).toList();
                // Append above every old position: IDENTITY inserts can precede orphan deletes.
                int nextOrder = receipt.getImages().stream().mapToInt(ItemReceiptImage::getSortOrder).max().orElse(-1) + 1;
                editFields(receipt, request);
                receipt.retainImages(request.keptImageIds());
                attach(receipt, images, uploaded, nextOrder);
                receipts.flush();
                entityManager.refresh(receipt);
                return new Saved(dto(receipt), removed);
            });
        } catch (RuntimeException ex) { cleanup(keys); throw ex; }
        // DB commit has succeeded. Never delete existing objects before this point.
        cleanup(saved.removedKeys());
        return saved.receipt();
    }

    @Transactional
    public ReceiptDto submit(long id, SubmitReceiptRequest request, CustomUserDetails user) {
        long owner = approverId(user);
        Account officer = activeApprover(owner);
        ItemReceipt receipt = lock(id, owner);
        if (receipt.getPostId() != null && receipt.getReceivedAt() != null) return dto(receipt);
        requireProcessable(receipt);
        requireCurrent(receipt, request.expectedUpdatedAt());
        activeCategory(receipt.getCategory().getCategoryId());
        if (receipt.getTitle().isBlank() || receipt.getDescription().isBlank() || receipt.getFoundLocation().isBlank()
                || receipt.getConditionAtReceipt() == null || receipt.getConditionAtReceipt().isBlank()
                || receipt.getFoundAt().isAfter(OffsetDateTime.now())) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Vui lòng hoàn thiện thông tin và tình trạng đồ vật trước khi tiếp nhận");
        }
        requireImageCount(receipt.getImages().size());
        if (receipt.getStorageLocation() == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Chọn nơi lưu trữ trước khi xác nhận tiếp nhận.");
        }
        locations.resolve(receipt.getStorageLocation().getId(), null);
        if (receipt.getImages().stream().noneMatch(image -> !image.isSensitive())) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Cần ít nhất một ảnh công khai để đăng bài.");
        }
        Post post = publisher.publishFromReceipt(receipt, officer);
        receipt.receiveAndPublish(officer, post.getId());
        receipts.flush();
        entityManager.refresh(receipt);
        return dto(receipt);
    }

    private long approverId(CustomUserDetails user) {
        if (user == null) throw new AppException(ErrorCode.UNAUTHORIZED);
        if (user.getRole() != AccountRole.APPROVER || user.getStatus() != AccountStatus.ACTIVE
                || !user.isAccountNonExpired() || !user.isAccountNonLocked()) throw new AppException(ErrorCode.FORBIDDEN);
        return user.getId();
    }

    private Account activeApprover(long id) {
        Account account = entityManager.find(Account.class, id, LockModeType.PESSIMISTIC_READ);
        if (account == null) throw new AppException(ErrorCode.FORBIDDEN);
        entityManager.refresh(account, LockModeType.PESSIMISTIC_READ);
        approverId(new CustomUserDetails(account));
        return account;
    }

    private Category activeCategory(Long id) {
        Category category = categories.findActiveForPostCreation(id).orElseThrow(() -> new AppException(ErrorCode.POST_CATEGORY_UNAVAILABLE));
        entityManager.refresh(category, LockModeType.PESSIMISTIC_READ);
        if (!category.isActive()) throw new AppException(ErrorCode.POST_CATEGORY_UNAVAILABLE);
        return category;
    }

    private ItemReceipt owned(long id, long owner) {
        return requireOwner(findReceipt(id), owner);
    }

    private ItemReceipt findReceipt(long id) {
        if (id < 1) throw new AppException(ErrorCode.BAD_REQUEST, "Mã phiếu không hợp lệ");
        return receipts.findIntake(id).orElseThrow(() -> new AppException(ErrorCode.RECEIPT_NOT_FOUND));
    }

    private ItemReceipt lock(long id, long owner) {
        ItemReceipt receipt = receipts.lockIntake(id).orElseThrow(() -> new AppException(ErrorCode.RECEIPT_NOT_FOUND));
        // OSIV may still contain the pre-upload entity, even after acquiring a lock.
        entityManager.refresh(receipt, LockModeType.PESSIMISTIC_WRITE);
        return requireOwner(receipt, owner);
    }

    private ItemReceipt requireOwner(ItemReceipt receipt, long owner) {
        if (receipt.getRecordedBy() == null || !Objects.equals(receipt.getRecordedBy().getId(), owner))
            throw new AppException(ErrorCode.RECEIPT_NOT_FOUND);
        return receipt;
    }

    private void requireDraft(ItemReceipt receipt) {
        if (!"DRAFT".equals(receipt.getStatus())) throw new AppException(ErrorCode.RECEIPT_NOT_EDITABLE);
        requireProcessable(receipt);
    }

    private void requireProcessable(ItemReceipt receipt) {
        if (!receipt.canProcess()) {
            throw new AppException(ErrorCode.RECEIPT_NOT_EDITABLE);
        }
    }
    private void requireCurrent(ItemReceipt receipt, OffsetDateTime expected) {
        if (expected == null || !receipt.getUpdatedAt().isEqual(expected)) throw new AppException(ErrorCode.RECEIPT_STALE);
    }
    private void requireImageCount(int count) {
        if (count < 1 || count > 5) throw new AppException(ErrorCode.BAD_REQUEST, "Hồ sơ cần từ 1 đến 5 ảnh thực tế");
    }
    private AppException invalidImages() { return new AppException(ErrorCode.BAD_REQUEST, "Danh sách ảnh giữ lại không hợp lệ. Vui lòng tải lại phiếu."); }
    private void validateKept(ItemReceipt receipt, List<Long> ids) {
        Set<Long> unique = new HashSet<>(ids);
        if (unique.size() != ids.size() || !receipt.getImages().stream().map(ItemReceiptImage::getId).toList().containsAll(ids)) throw invalidImages();
    }
    private void validateInput(SaveReceiptRequest request) {
        if (request.foundAt().isAfter(OffsetDateTime.now())) throw new AppException(ErrorCode.BAD_REQUEST, "Thời gian nhặt không được ở tương lai");
        if (!categories.existsByCategoryIdAndActiveTrue(request.categoryId())) throw new AppException(ErrorCode.POST_CATEGORY_UNAVAILABLE);
    }
    private void editFields(ItemReceipt receipt, SaveReceiptRequest request) {
        receipt.assignLocation(locations.resolve(request.storageLocationId(), receipt.getStorageLocation()));
        receipt.edit(activeCategory(request.categoryId()), request.title(), request.description(), request.conditionAtReceipt(),
                request.foundLocation(), request.foundAt(), request.privateIdentifiers(), request.note());
        if (request.itemSummary() != null) receipt.recordItems(request.itemSummary());
    }
    private Map<Integer, ValidatedImage> validateOriginals(List<MultipartFile> files, List<Integer> indexes, int imageCount) {
        List<Integer> positions = indexes == null ? List.of() : indexes;
        int fileCount = files == null ? 0 : files.size();
        if (positions.size() != fileCount || new HashSet<>(positions).size() != fileCount
                || positions.stream().anyMatch(i -> i == null || i < 0 || i >= imageCount)) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Ảnh gốc phải đi kèm đúng ảnh đã che. Vui lòng kiểm tra lại danh sách ảnh.");
        }
        if (fileCount == 0) return Map.of();
        List<ValidatedImage> originals = validator.validate(files);
        Map<Integer, ValidatedImage> result = new HashMap<>();
        for (int i = 0; i < positions.size(); i++) result.put(positions.get(i), originals.get(i));
        return result;
    }
    private List<ImageKeys> upload(long owner, List<ValidatedImage> images, Map<Integer, ValidatedImage> originals, List<String> keys) {
        String prefix = "receipts/" + owner + "/";
        List<ImageKeys> uploaded = new ArrayList<>();
        for (int i = 0; i < images.size(); i++) {
            String key = uploadImage(prefix, images.get(i), keys);
            ValidatedImage original = originals.get(i);
            String originalKey = original == null ? null : uploadImage(prefix + "originals/", original, keys);
            uploaded.add(new ImageKeys(key, originalKey));
        }
        return uploaded;
    }
    private String uploadImage(String prefix, ValidatedImage image, List<String> keys) {
        String key = prefix + UUID.randomUUID() + "." + image.extension();
        keys.add(key);
        storage.put(key, image.bytes(), image.mime());
        return key;
    }
    private void attach(ItemReceipt receipt, List<ValidatedImage> images, List<ImageKeys> keys, int start) {
        for (int i = 0; i < images.size(); i++) {
            ImageKeys pair = keys.get(i);
            ValidatedImage image = images.get(i);
            receipt.addImage(new ItemReceiptImage(pair.publicKey(), pair.originalKey(), start + i, image.mime(), image.bytes().length));
        }
    }
    private void cleanup(List<String> keys) {
        for (String key : keys) try { storage.delete(key); } catch (RuntimeException ex) { log.warn("Could not clean up receipt image {}", key); }
    }
    private String imageUrl(ItemReceiptImage image) { return storage.readUrl(image.getStorageKey(), image.getImageUrl()); }
    private ReceiptSummaryDto summary(ItemReceipt r) {
        return new ReceiptSummaryDto(r.getId(), r.getReceiptCode(), r.getTitle(), r.getCategory().getName(),
                r.getFoundLocation(), r.getFoundAt(), r.getRecordedAt(), r.getStatus(), r.getReviewStatus(),
                r.getImages().isEmpty() ? null : imageUrl(r.getImages().getFirst()),
                r.getStorageLocation() == null ? null : r.getStorageLocation().getName(),
                r.getSource(), r.getRecordedBy().getFullName(), r.canProcess());
    }
    private ReceiptDto dto(ItemReceipt r) {
        return mapper.detail(r);
    }
    private record Saved(ReceiptDto receipt, List<String> removedKeys) {}
    private record ImageKeys(String publicKey, String originalKey) {}
}
