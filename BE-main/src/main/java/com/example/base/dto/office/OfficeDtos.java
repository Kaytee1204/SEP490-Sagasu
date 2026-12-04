package com.example.base.dto.office;

import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.List;
import com.example.base.dto.claim.ClaimDetailDto;
import com.example.base.dto.claim.ClaimAnswerRequest;

public final class OfficeDtos {
    private OfficeDtos() {}
    public record PageData<T>(List<T> content, int page, long totalElements, int totalPages) {}
    public record Moderation(@NotBlank @Pattern(regexp="VISIBLE|HIDDEN") String status,
        @NotBlank @Size(max=2000) String reason, @NotNull OffsetDateTime expectedUpdatedAt) {}
    public record LocationInput(@NotBlank @Size(max=40) String code, @NotBlank @Size(max=150) String name,
        Long parentId, boolean active,
        @Min(value = 1, message = "Số lượng chứa của kho phải từ 1 trở lên.")
        @Max(value = 10000, message = "Số lượng chứa tối đa của kho là 10.000.")
        Integer capacity) {
        public LocationInput(String code, String name, Long parentId, boolean active) {
            this(code, name, parentId, active, 100);
        }
    }
    public record LocationView(Long id, String code, String name, Long parentId, boolean active,
        long usedSlots, int maxSlots, boolean full) {
        public LocationView(Long id, String code, String name, Long parentId, boolean active) {
            this(id, code, name, parentId, active, 0L, 100, false);
        }
    }
    public record ReceiptView(Long id, String code, Long postId, String title, String status, String condition,
        String location, Long locationId, String receivedBy, OffsetDateTime receivedAt, String finderName, String finderContact,
        String items, String categoryName, String thumbnailUrl) {}
    public record PostView(Long id, String title, String description, String postType, String status,
        String moderationStatus, String custodyMode, String category, String author, String authorEmail,
        String location, OffsetDateTime createdAt, OffsetDateTime updatedAt, String moderationNote,
        String moderatedBy, OffsetDateTime moderatedAt, List<String> images, ReceiptView receipt,
        Long authorId, String owner, Long ownerId, String privateIdentifiers, String receiptPrivateIdentifiers,
        List<String> originalImages) {
        public PostView(Long id, String title, String description, String postType, String status,
                String moderationStatus, String custodyMode, String category, String author, String authorEmail,
                String location, OffsetDateTime createdAt, OffsetDateTime updatedAt, String moderationNote,
                String moderatedBy, OffsetDateTime moderatedAt, List<String> images, ReceiptView receipt,
                Long authorId, String owner, Long ownerId, String privateIdentifiers, String receiptPrivateIdentifiers) {
            this(id, title, description, postType, status, moderationStatus, custodyMode, category, author, authorEmail,
                    location, createdAt, updatedAt, moderationNote, moderatedBy, moderatedAt, images, receipt,
                    authorId, owner, ownerId, privateIdentifiers, receiptPrivateIdentifiers, List.of());
        }
    }
    public record ClaimantOption(Long id, String name, String email) {}
    public record CounterItemOption(Long postId, String code, String title) {}
    public record CounterItemPreview(Long postId, String code, String title, String category, String description,
        String foundLocation, OffsetDateTime foundAt, String storageLocation, OffsetDateTime receivedAt, String imageUrl,
        List<OfficeWorkflowDtos.IntakePostImage> images) {}
    public record Submission(@NotNull @Positive Long postId, @Positive Long claimantId,
        @Size(max=150) String claimantName, @Email @Size(max=255) String claimantEmail,
        @Pattern(regexp = "^$|^(0|\\+84)[0-9]{9,10}$",
            message = "Nhập số điện thoại hợp lệ, ví dụ 0912345678 hoặc +84912345678.") String claimantPhone,
        @NotBlank @Size(max=5000) String description,
        @Size(max=5000) String evidenceNote,
        @NotBlank @Size(max=160) String questionnaireVersion,
        @NotNull @Size(max=24) List<@jakarta.validation.Valid ClaimAnswerRequest> answers) {
        public Submission(Long postId, Long claimantId, String claimantName, String claimantEmail,
                String claimantPhone, String description, String evidenceNote) {
            this(postId,claimantId,claimantName,claimantEmail,claimantPhone,description,evidenceNote,null,null);
        }
    }
    public record Decision(@NotBlank @Pattern(regexp="APPROVED|REJECTED") String decision,
        @NotBlank @Size(max=2000) String reason, @NotNull @PositiveOrZero Long expectedVersion,
        OffsetDateTime scheduledAt, @Size(max=1000) String location,
        @Email @Size(max=255) String email, @Size(max=2000) String appointmentNote) {}
    public record AppointmentView(Long id, OffsetDateTime scheduledAt, String location, String note, String status,
        String responseStatus, OffsetDateTime responseDeadline, String cancellationReason, OffsetDateTime emailSentAt) {}
    public record AnswerView(Long id, String question, String answer, String section) {}
    public record ClaimGroup(long postId,String title,String thumbnail,long claims,long people,long waiting,
                             OffsetDateTime latest,String stage) {}
    public record GroupedClaims(PageData<ClaimGroup> page, java.util.Map<String,Long> counts) {}
    public record PriorAppealImage(long id, String url, String name) {}
    public record PriorAppealReply(long id, String question, String response, List<PriorAppealImage> images) {}
    public record PriorAppeal(long reportId, String reason, String description,
                              List<PriorAppealImage> images, List<PriorAppealReply> replies) {}
    public record ClaimView(Long id, Long postId, String postTitle, String status, String channel,
        Long claimantId, String claimantName, String claimantEmail, String claimantPhone, String createdBy,
        String description, String evidenceNote, String privateIdentifiers, long version,
        OffsetDateTime createdAt, ReceiptView receipt, List<ClaimDetailDto.EvidenceDto> evidence,
        List<ClaimDetailDto.ActivityDto> activities, AppointmentView appointment, List<AnswerView> answers,
        String stage, OffsetDateTime collectionAt, boolean canReview, boolean ownRequest,
        boolean canCancel, String priorWrongRecipientConclusion, String closeReason, List<PriorAppeal> priorP2pAppeals) {}
    public record ReviewResult(Long id, String status, String emailStatus) {}
}
