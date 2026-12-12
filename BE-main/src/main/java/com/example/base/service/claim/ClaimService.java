package com.example.base.service.claim;

import com.example.base.dto.claim.*;
import com.example.base.entity.*;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.repository.*;
import com.example.base.security.CustomUserDetails;
import com.example.base.service.report.SubmissionRestrictions;
import com.example.base.storage.ImageStorage;
import com.example.base.storage.ImageValidator;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.time.OffsetDateTime;
import java.util.*;

@Service @RequiredArgsConstructor @Slf4j
public class ClaimService {
    private static final Set<String> FILTERS = Set.of("ALL", "HISTORY", "PENDING", "APPROVED", "REJECTED", "CANCELLED", "COMPLETED", "CLOSED");
    private static final Set<String> ACTIVE_STATUSES = Set.of("PENDING", "APPROVED");
    private static final Set<String> RETRYABLE_STATUSES = Set.of("REJECTED", "CANCELLED");
    private static final String OFFICE_TRANSFER_PENDING = "Bạn đang nhờ văn phòng giữ đồ. Văn phòng sẽ xét các yêu cầu nhận đồ sau khi tiếp nhận. Muốn tự xét duyệt, hãy hủy yêu cầu gửi đồ cho văn phòng trước (mục Theo dõi giao đồ cho văn phòng).";
    private final ClaimRepository claims;
    private final P2pClaimAppealService appeals;
    private final ClaimDailyLimit dailyLimit;
    private final SubmissionRestrictions restrictions;
    private final ClaimActivityRepository activities;
    private final PostRepository posts;
    private final AccountRepository accounts;
    private final ClaimRoutingPolicy routing;
    private final P2pHandoverRepository handovers;
    private final ImageStorage storage;
    private final ImageValidator validator;
    private final PlatformTransactionManager transactionManager;
    private final EntityManager entityManager;
    private final ClaimQuestionnaireService questionnaires;
    private final com.example.base.service.chat.ChatConversationService chatConversations;
    private final com.example.base.service.notification.NotificationService notifications;
    private final com.example.base.service.office.OfficeReturnService officeReturns;
    private final com.example.base.service.office.OfficeClaimProgress officeProgress;

    public ClaimResultDto submit(long postId, SubmitClaimRequest request, List<MultipartFile> files, CustomUserDetails user) {
        return create(postId, null, request, files, user);
    }

    /** A retry creates another dossier; rejected/cancelled claims and evidence are immutable. */
    public ClaimResultDto retry(long previousId, SubmitClaimRequest request, List<MultipartFile> files, CustomUserDetails user) {
        Long postId = new TransactionTemplate(transactionManager).execute(tx -> {
            Account actor = activeActor(user);
            Claim old = claim(previousId);
            requireRetryOwner(old, actor.getId());
            return old.getPost().getId();
        });
        return create(postId, previousId, request, files, user);
    }

    private ClaimResultDto create(long postId, Long previousId, SubmitClaimRequest request,
                                  List<MultipartFile> files, CustomUserDetails user) {
        validateSubmission(request);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        // Fail before uploading, then recheck under the post lock after network I/O.
        long actorId = transaction.execute(tx -> {
            Account actor = activeActor(user);
            Post post = post(postId);
            validateNewClaim(post, actor.getId(), previousId);
            restrictions.checkAvailable(actor.getId(), SubmissionRestrictions.Action.CLAIM);
            questionnaires.validateAndSnapshot(post, request);
            return actor.getId();
        });
        var images = validator.validate(files);
        List<String> uploaded = new ArrayList<>();
        try {
            for (var image : images) {
                String key = "claims/" + actorId + "/" + UUID.randomUUID() + "." + image.extension();
                uploaded.add(key); // Include uncertain PUTs so failed submissions can be compensated.
                storage.put(key, image.bytes(), image.mime());
            }
            return transaction.execute(tx -> {
                Post post = lockPost(postId);
                Account actor = activeActor(user);
                ItemReceipt receipt = routing.lockReceipt(post);
                validateNewClaim(post, actor.getId(), previousId);
                restrictions.requireAvailableForSubmission(actor.getId(), SubmissionRestrictions.Action.CLAIM);
                dailyLimit.requireAvailable(actor.getId());
                Claim claim = Claim.submit(post, actor, request.description(), request.evidenceNote(), receipt);
                questionnaires.validateAndSnapshot(post, request).forEach(claim::addAnswer);
                for (int i = 0; i < images.size(); i++) {
                    var image = images.get(i);
                    claim.addEvidence(new ClaimEvidence(uploaded.get(i), safeName(files.get(i).getOriginalFilename()),
                            image.mime(), image.bytes().length, image.hash(), i));
                }
                claims.saveAndFlush(claim);
                activities.saveAndFlush(new ClaimActivity(claim, actor, "SUBMIT", null, null));
                notifications.notifyUser(
                        post.getAccount().getId(),
                        "CLAIM_SUBMITTED",
                        "Có yêu cầu nhận đồ mới (#" + claim.getId() + ")",
                        name(actor) + " vừa gửi hồ sơ xác minh quyền sở hữu cho bài đăng \"" + post.getTitle() + "\". Vui lòng kiểm tra và xét duyệt.",
                        "/bai-dang/" + post.getId() + "/claims/" + claim.getId(),
                        true
                );
                return result(claim);
            });
        } catch (RuntimeException failure) {
            for (String key : uploaded) {
                try { storage.delete(key); }
                catch (RuntimeException cleanupFailure) { log.error("Could not clean up claim evidence {}", key); }
            }
            if (failure instanceof DataIntegrityViolationException) throw new AppException(ErrorCode.CLAIM_DUPLICATE);
            throw failure;
        }
    }

    @Transactional(readOnly = true)
    public ClaimQuestionnaireDto questionnaire(long postId, CustomUserDetails user) {
        Account actor = activeActor(user);
        Post post = post(postId);
        validateNewClaim(post, actor.getId(), null);
        restrictions.checkAvailable(actor.getId(), SubmissionRestrictions.Action.CLAIM);
        return questionnaires.forCategory(post.getCategory());
    }

    @Transactional(readOnly = true)
    public ClaimResultDto latestOnPost(long postId, CustomUserDetails user) {
        Account actor = activeActor(user);
        if (postId <= 0) throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        Post post = post(postId);
        return claims.findFirstByPost_IdAndClaimant_IdAndClaimTypeOrderByCreatedAtDescIdDesc(postId, actor.getId(), post.getCustodyMode())
                .map(this::result).orElse(null);
    }

    /** Page by posts so a post and its claim history never split across list pages. */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ClaimPostGroupDto.PageData grouped(int page, int size, String status, boolean sent, Long selectedPostId, CustomUserDetails user) {
        Account actor = activeActor(user);
        var paging = pageable(page, size);
        String selectedStatus = filter(status);
        String scope = sent ? "c.claimant.id=:actorId and c.claimType in ('P2P','OFFICE')"
                : "c.post.account.id=:actorId and c.claimType='P2P'";
        String where = " from Claim c where " + scope
                + " and (:postId is null or c.post.id=:postId)";
        var count = entityManager.createQuery("select count(distinct c.post.id)" + where
                + " and (:status='ALL' or c.status=:status or (:status='HISTORY' and c.status in ('COMPLETED','REJECTED','CANCELLED','CLOSED')))", Long.class)
                .setParameter("actorId", actor.getId()).setParameter("postId", selectedPostId).setParameter("status", selectedStatus).getSingleResult();
        var ids = entityManager.createQuery("select c.post.id" + where + " group by c.post.id"
                + " having (:status='ALL' or sum(case when c.status=:status or (:status='HISTORY' and c.status in ('COMPLETED','REJECTED','CANCELLED','CLOSED')) then 1 else 0 end)>0)"
                + " order by max(case when c.status='PENDING' then 1 else 0 end) desc, max(c.createdAt) desc, c.post.id desc", Long.class)
                .setParameter("actorId", actor.getId()).setParameter("postId", selectedPostId).setParameter("status", selectedStatus)
                .setFirstResult((int) paging.getOffset()).setMaxResults(size).getResultList();
        if (ids.isEmpty()) return new ClaimPostGroupDto.PageData(List.of(), page, size, count, (int) Math.ceil((double) count / size));
        var records = entityManager.createQuery("select c from Claim c join fetch c.post p join fetch p.account"
                + " join fetch c.claimant where " + scope
                + " and c.post.id in :ids order by c.createdAt desc, c.id desc", Claim.class)
                .setParameter("actorId", actor.getId()).setParameter("ids", ids).getResultList();
        var officeIds = sent ? records.stream().filter(Claim::isOffice).map(Claim::getId).toList() : List.<Long>of();
        var stages = officeIds.isEmpty() ? Map.<Long, String>of() : officeProgress.stages(officeIds);
        var summaries = page(new org.springframework.data.domain.PageImpl<>(records), 1, records.size(), stages).content();
        var groups = ids.stream().map(postId -> {
            var items = summaries.stream().filter(c -> c.postId().equals(postId)).toList();
            var first = items.getFirst();
            long people = records.stream().filter(c -> c.getPost().getId().equals(postId))
                    .map(c -> c.getClaimant().getId()).distinct().count();
            return new ClaimPostGroupDto(postId, first.postTitle(), first.postThumbnailUrl(), people,
                    items.stream().filter(c -> "PENDING".equals(c.status())).count(), items);
        }).toList();
        return new ClaimPostGroupDto.PageData(groups, page, size, count, (int) Math.ceil((double) count / size));
    }

    @Transactional(readOnly = true)
    public ClaimPageDto mine(int page, int size, String status, CustomUserDetails user) {
        Account actor = activeActor(user);
        return page(claims.findMine(actor.getId(), filter(status), pageable(page, size)), page, size);
    }

    @Transactional(readOnly = true)
    public ClaimPageDto received(int page, int size, String status, CustomUserDetails user) {
        Account actor = activeActor(user);
        return page(claims.findReceived(actor.getId(), filter(status), pageable(page, size)), page, size);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public long pendingReviewCount(CustomUserDetails user) {
        var pendingIds = claims.findPendingReviewIds(activeActor(user).getId());
        if (pendingIds.isEmpty()) return 0;
        long endedByDispute = claims.findLatestDisputeOutcomes(pendingIds).stream()
                .filter(outcome -> ClaimRepository.disputeEndsReview((String) outcome[1]))
                .count();
        return pendingIds.size() - endedByDispute;
    }

    @Transactional(readOnly = true)
    public ClaimPageDto office(int page, int size, String status, CustomUserDetails user) {
        Account actor = activeActor(user);
        // DaiHV integration: office dossier access follows the Approver role.
        if (actor.getRole() != AccountRole.APPROVER) throw new AppException(ErrorCode.FORBIDDEN);
        return page(claims.findOffice(filter(status), pageable(page, size)), page, size);
    }

    @Transactional(readOnly = true)
    public ClaimPageDto onPost(long postId, int page, int size, String status, CustomUserDetails user) {
        Account actor = activeActor(user);
        Post post = post(postId);
        boolean approver = actor.getRole() == AccountRole.APPROVER; // Office reviewer; repository parameter retains its legacy name.
        if (!Objects.equals(post.getAccount().getId(), actor.getId()) && !approver) throw missing();
        return page(claims.findOnPost(postId, actor.getId(), approver, filter(status), pageable(page, size)), page, size);
    }

    @Transactional(readOnly = true)
    public ClaimDetailDto detail(long id, CustomUserDetails user) {
        return readDetail(id, null, user);
    }

    @Transactional(readOnly = true)
    public ClaimDetailDto detailOnPost(long postId, long id, CustomUserDetails user) {
        return readDetail(id, postId, user);
    }

    private ClaimDetailDto readDetail(long id, Long expectedPostId, CustomUserDetails user) {
        Account actor = activeActor(user);
        Claim claim = claim(id);
        Post post = claim.getPost();
        if (expectedPostId != null && !Objects.equals(post.getId(), expectedPostId)) throw missing();
        boolean claimant = Objects.equals(claim.getClaimant().getId(), actor.getId());
        boolean reviewer = routing.reviewer(claim, actor);
        if (!claimant && !reviewer) throw missing();
        // Never generate evidence URLs until participation has been checked.
        var evidence = claim.getEvidence().stream().map(image -> new ClaimDetailDto.EvidenceDto(
                image.getId(), storage.readUrl(image.getStorageKey(), null), image.getOriginalName(),
                image.getMimeType(), image.getSizeBytes())).toList();
        var timeline = activities.findByClaim_IdOrderByCreatedAtAscIdAsc(id).stream()
                .map(event -> new ClaimDetailDto.ActivityDto(event.getId(),
                        event.getActor() == null && "CONFIRM_RECEIPT".equals(event.getAction()) ? "AUTO_CONFIRM" : event.getAction(),
                        event.getActor() == null ? "Hệ thống" : name(event.getActor()),
                        event.getFromStatus(), event.getToStatus(), event.getReason(), event.getCreatedAt())).toList();
        boolean open = routing.matches(claim, Set.of("OPEN"));
        boolean officeTransferPending = !claim.isOffice() && "PENDING".equals(claim.getStatus())
                && claims.hasPendingOfficeTransfer(post.getId());
        String disputeOutcome = claim.isOffice() ? null : claims.findLatestDisputeOutcome(id);
        boolean resubmissionBlocked = claimant && RETRYABLE_STATUSES.contains(claim.getStatus())
                && claims.hasResubmissionBlock(post.getId(), actor.getId());
        boolean retry = claimant && RETRYABLE_STATUSES.contains(claim.getStatus()) && open
                && !resubmissionBlocked
                && !claims.existsByPost_IdAndClaimant_IdAndStatusIn(post.getId(), actor.getId(), ACTIVE_STATUSES);
        return new ClaimDetailDto(claim.getId(), post.getId(), post.getTitle(), post.getStatus(),
                claim.getClaimant().getId(), name(claim.getClaimant()), name(post.getAccount()), claim.getStatus(),
                claim.getDescription(), claim.getEvidenceNote(), claim.getCreatedAt(), claim.getUpdatedAt(), claim.getVersion(),
                reviewer && open && "PENDING".equals(claim.getStatus()) && !ClaimRepository.disputeEndsReview(disputeOutcome)
                        && !officeTransferPending,
                claimant && cancellable(claim), retry,
                resubmissionBlocked, evidence, timeline,
                claim.getAnswers().stream().map(answer -> new ClaimDetailDto.AnswerDto(answer.getQuestionCode(),
                        answer.getQuestionLabel(), answer.getAnswerText(), answer.getSectionTitle(),
                        answer.getTemplateCode(), answer.getTemplateVersion())).toList(), chatConversations.canOpen(claim),
                claim.getClaimType(), claim.getReceipt() == null || claim.getReceipt().getStorageLocation() == null
                        ? null : claim.getReceipt().getStorageLocation().getName(), claim.getCloseReason(), claim.getClosedAt(),
                reviewer && revocable(claim), disputeOutcome, reviewer && !claim.isOffice() && "PENDING".equals(claim.getStatus())
                        ? claims.lastWrongRecipientConclusion(id) : null, officeTransferPending);
    }

    @Transactional
    public ClaimResultDto review(long id, ReviewClaimRequest request, CustomUserDetails user) {
        Account actor = activeActor(user);
        Post post = lockPost(claimPostId(id));
        routing.lockReceipt(post);
        Claim claim = lockClaim(id);
        // DaiHV integration: office approval must use OfficeClaimService, which creates the appointment.
        if (claim.isOffice()) throw new AppException(ErrorCode.BAD_REQUEST, "Duyệt hồ sơ tại mục Yêu cầu nhận đồ của văn phòng.");
        if (!routing.reviewer(claim, actor)) throw missing();
        if (request == null || !Set.of("APPROVED", "REJECTED").contains(Objects.toString(request.decision(), ""))
                || (request.reason() != null && request.reason().length() > 2000)) {
            throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        }
        boolean approved = "APPROVED".equals(request.decision());
        if (approved && !request.evidenceVerified()) {
            throw new AppException(ErrorCode.CLAIM_INPUT_INVALID, "Vui lòng xác nhận đã đối chiếu thông tin với món đồ.");
        }
        if (!approved && (request.reason() == null || request.reason().isBlank())) {
            throw new AppException(ErrorCode.CLAIM_INPUT_INVALID, "Vui lòng nhập lý do từ chối.");
        }
        requireVersion(claim, request.expectedVersion());
        if (ClaimRepository.disputeEndsReview(claims.findLatestDisputeOutcome(id))) {
            throw new AppException(ErrorCode.CLAIM_STATE_INVALID, "Tranh chấp đã bị bác. Hồ sơ này không còn được xét duyệt.");
        }
        if (!routing.matches(claim, Set.of("OPEN")) || !"PENDING".equals(claim.getStatus())) throw stateChanged();
        if (claims.hasPendingOfficeTransfer(post.getId())) throw new AppException(ErrorCode.CLAIM_STATE_INVALID, OFFICE_TRANSFER_PENDING);
        if (approved) {
            if ((request.reason() == null || request.reason().isBlank()) && claims.lastWrongRecipientConclusion(id) != null)
                throw new AppException(ErrorCode.CLAIM_INPUT_INVALID, "Hãy ghi căn cứ mới để chấp thuận lại người từng được xác minh là duyệt nhầm.");
            if (claims.existsByPost_IdAndStatusIn(post.getId(), Set.of("APPROVED"))) throw stateChanged();
            if (appeals.hasUnresolvedAppeal(post.getId())) {
                throw new AppException(ErrorCode.CLAIM_STATE_INVALID, "Vui lòng chờ kết quả tranh chấp trước khi chấp thuận người nhận.");
            }
            post.reserveForClaim();
        }
        claim.review(request.decision());
        if (approved) chatConversations.forApprovedClaim(claim);
        String reviewNote = request.reason();
        if (approved && (reviewNote == null || reviewNote.isBlank())) {
            reviewNote = "Người nhặt xác nhận đã đối chiếu hồ sơ với món đồ.";
        }
        activities.save(new ClaimActivity(claim, actor,
                approved ? "APPROVE" : "REJECT", "PENDING", reviewNote));
        claims.flush();
        if (approved) {
            var deadline = appeals.open(claim);
            notifications.notifyUser(
                    claim.getClaimant().getId(),
                    "CLAIM_APPROVED",
                    "Yêu cầu nhận đồ #" + claim.getId() + " đã được chấp nhận",
                    "Chủ bài đăng \"" + post.getTitle() + "\" đã chấp nhận yêu cầu nhận đồ của bạn."
                            + (deadline == null ? " Bạn có thể nhắn tin trao đổi trực tiếp." : " Chat hiện chỉ xem. Hãy chờ hết thời hạn gửi tranh chấp 24 giờ và chờ xử lý mọi tranh chấp trước khi giao đồ."),
                    "/bai-dang/" + post.getId() + "/claims/" + claim.getId(),
                    true
            );
        } else {
            notifications.notifyUserWithEmail(
                    claim.getClaimant().getId(),
                    "CLAIM_REJECTED",
                    "Yêu cầu nhận đồ #" + claim.getId() + " bị từ chối",
                    "Chủ bài đăng \"" + post.getTitle() + "\" đã từ chối yêu cầu nhận đồ của bạn. Lý do: " + request.reason(),
                    "/bai-dang/" + post.getId() + "/claims/" + claim.getId(),
                    "Yêu cầu nhận đồ của bạn đã bị từ chối. Mở hồ sơ để xem kết quả và lý do."
            );
        }
        return result(claim);
    }

    @Transactional
    public ClaimResultDto revokeApproval(long id, RevokeClaimApprovalRequest request, CustomUserDetails user) {
        Account actor = activeActor(user);
        // Same lock order as approval, custody transfer and recording a handover.
        Post post = lockPost(claimPostId(id));
        routing.lockReceipt(post);
        Claim claim = lockClaim(id);
        if (!routing.reviewer(claim, actor)) throw missing();
        if (request == null || request.reason() == null || request.reason().isBlank()
                || request.reason().length() > 2000) throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        requireVersion(claim, request.expectedVersion());
        if (!revocable(claim)) throw stateChanged();
        var window = appeals.handoverWindow(claim);
        if (window != null && window.state() == P2pClaimAppealService.State.REVIEW_REQUIRED) {
            if (!Boolean.TRUE.equals(request.custodyConfirmed()))
                throw new AppException(ErrorCode.CLAIM_INPUT_INVALID, "Vui lòng xác nhận bạn vẫn đang giữ món đồ.");
        }
        reopenApproval(claim, post, actor, request.reason());
        return result(claim);
    }

    @Transactional
    public void reopenApprovalForReview(long claimId, String reason, CustomUserDetails user) {
        Account manager = activeManager(user);
        Post post = lockPost(claimPostId(claimId));
        routing.lockReceipt(post);
        Claim claim = lockClaim(claimId);
        if (claim.isOffice() || !"APPROVED".equals(claim.getStatus())
                || !routing.matches(claim, Set.of("RESERVED")) || handovers.existsByClaimId(claimId)) {
            throw stateChanged();
        }
        reopenApproval(claim, post, manager, reason);
    }

    @Transactional
    public void finishOfficeAppealReview(long postId) {
        officeReturns.finishAppealReview(postId);
    }

    @Transactional
    public void rejectReportedClaim(long claimId, String reason, CustomUserDetails user) {
        Account manager = activeManager(user);
        Post post = lockPost(claimPostId(claimId));
        routing.lockReceipt(post);
        Claim claim = lockClaimForWorkflow(claimId);
        if (claim.getClaimant() == null || !routing.matches(claim, Set.of("OPEN", "RESERVED"))
                || !Set.of("PENDING", "NEEDS_INFO").contains(claim.getStatus())) throw stateChanged();
        rejectClaim(claim, manager, reason);
    }

    @Transactional
    public void rejectClaimAfterAppeal(long claimId, String reason, CustomUserDetails user) {
        Account manager = activeManager(user);
        lockPost(claimPostId(claimId));
        Claim claim = lockClaimForWorkflow(claimId);
        if (claim.getClaimant() == null) throw missing();
        if (!"PENDING".equals(claim.getStatus())) throw stateChanged();
        rejectClaim(claim, manager, reason);
    }

    private void rejectClaim(Claim claim, Account manager, String reason) {
        String previousStatus = claim.getStatus();
        claim.review("REJECTED");
        activities.save(new ClaimActivity(claim, manager, "REJECT", previousStatus, reason));
        claims.flush();
        String title = "Yêu cầu nhận đồ #" + claim.getId() + " bị từ chối";
        if (claim.isOffice()) {
            notifications.notifyUser(claim.getClaimant().getId(), "CLAIM_REJECTED", title, reason,
                    "/van-phong/claims/" + claim.getId(), true);
        } else {
            notifications.notifyUserWithEmail(claim.getClaimant().getId(), "CLAIM_REJECTED", title, reason,
                    "/bai-dang/" + claim.getPost().getId() + "/claims/" + claim.getId(),
                    "Yêu cầu nhận đồ của bạn đã bị từ chối. Mở hồ sơ để xem kết quả và lý do.");
        }
    }

    private void reopenApproval(Claim claim, Post post, Account actor, String reason) {
        claim.review("PENDING");
        post.reopenAfterClaimCancellation();
        activities.save(new ClaimActivity(claim, actor, "REVOKE_APPROVAL", "APPROVED", reason));
        claims.flush();
        appeals.reopen(claim);
        chatConversations.notifyChanged(claim);
        notifications.notifyUserWithEmail(claim.getClaimant().getId(), "CLAIM_APPROVAL_REVOKED",
                "Đã thu hồi chấp thuận yêu cầu nhận đồ #" + claim.getId(),
                "Yêu cầu cho bài đăng " + post.getTitle() + " được đưa về chờ xét duyệt. Lý do: "
                        + reason.strip() + ". Cuộc trò chuyện được giữ để xem lịch sử.",
                "/bai-dang/" + post.getId() + "/claims/" + claim.getId(),
                "Chấp thuận đã được thu hồi và hồ sơ của bạn đã quay về chờ xét duyệt. Mở hồ sơ để xem lý do.");
    }

    private boolean revocable(Claim claim) {
        return !claim.isOffice() && "APPROVED".equals(claim.getStatus())
                && routing.matches(claim, Set.of("RESERVED")) && !handovers.existsByClaimId(claim.getId())
                && !Boolean.TRUE.equals(entityManager.createNativeQuery(
                    """
                    select exists(select 1 from report_hold where post_id=:postId and released_at is null
                      union all
                      select 1 from p2p_handover_issue i join report r using(report_id) join claim c on c.claim_id=r.claim_id
                      where c.post_id=:postId and i.phase='BEFORE' and r.status in ('OPEN','IN_REVIEW')
                      union all
                      select 1 from p2p_claim_approval a join claim c on c.claim_id=a.approved_claim_id
                      join p2p_claim_appeal appeal using(approval_id) join report_recovery x using(report_id)
                      where c.post_id=:postId and a.closed_at is null and x.confirmed_at is null)
                    """)
                    .setParameter("postId", claim.getPost().getId()).getSingleResult())
                && !appeals.hasUnresolvedAppeal(claim.getPost().getId());
    }

    @Transactional
    public ClaimResultDto cancel(long id, CancelClaimRequest request, CustomUserDetails user) {
        Account actor = activeActor(user);
        Post post = lockPost(claimPostId(id));
        routing.lockReceipt(post);
        Claim claim = lockClaimForWorkflow(id);
        if (claim.getClaimant() == null || !Objects.equals(claim.getClaimant().getId(), actor.getId())) throw missing();
        if (request == null || (request.reason() != null && request.reason().length() > 2000)) {
            throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        }
        requireVersion(claim, request.expectedVersion());
        if (!cancellable(claim)) throw stateChanged();
        String previous = claim.getStatus();
        claim.cancel();
        activities.save(new ClaimActivity(claim, actor, "CANCEL", previous, request.reason()));
        claims.flush();
        if (claim.isOffice()) {
            appeals.onPendingClaimWithdrawn(claim);
            finishOfficeAppealReview(post.getId());
            notifications.notifyRoles(List.of(AccountRole.APPROVER), actor.getId(), "CLAIM_CANCELLED",
                    "Người yêu cầu đã rút hồ sơ nhận đồ #" + claim.getId(),
                    name(actor) + " đã rút yêu cầu nhận đồ cho bài đăng \"" + post.getTitle() + "\".",
                    "/approver/office-claims/post/" + post.getId(), false);
            return result(claim);
        }
        chatConversations.notifyChanged(claim);
        if ("PENDING".equals(previous)) appeals.onPendingClaimWithdrawn(claim);
        if ("APPROVED".equals(previous) && "RESERVED".equals(post.getStatus())
                && !claims.existsByPost_IdAndStatusIn(post.getId(), Set.of("APPROVED"))) {
            post.reopenAfterClaimCancellation();
            appeals.reopen(claim);
        }
        notifications.notifyUser(
                post.getAccount().getId(),
                "CLAIM_CANCELLED",
                "Người yêu cầu đã hủy hồ sơ nhận đồ #" + claim.getId(),
                name(actor) + " đã rút lại yêu cầu nhận đồ cho bài đăng \"" + post.getTitle() + "\".",
                "/bai-dang/" + post.getId() + "/claims/" + claim.getId(),
                false
        );
        return result(claim);
    }

    private void validateNewClaim(Post post, long actorId, Long previousId) {
        if (Objects.equals(post.getAccount().getId(), actorId) || (post.getCreatedBy() != null && Objects.equals(post.getCreatedBy().getId(), actorId))) {
            throw new AppException(ErrorCode.CLAIM_SELF_NOT_ALLOWED);
        }
        if (claims.hasResubmissionBlock(post.getId(), actorId))
            throw new AppException(ErrorCode.CLAIM_RESUBMISSION_BLOCKED);
        if (!routing.canSubmit(post)) throw new AppException(ErrorCode.CLAIM_POST_UNAVAILABLE);
        if (previousId != null) {
            Claim old = claim(previousId);
            requireRetryOwner(old, actorId);
            if (!Objects.equals(old.getPost().getId(), post.getId())) throw missing();
            if (!Objects.equals(old.getClaimType(), post.getCustodyMode())) throw stateChanged();
        }
        if (claims.existsByPost_IdAndClaimant_IdAndStatusIn(post.getId(), actorId, ACTIVE_STATUSES)) {
            throw new AppException(ErrorCode.CLAIM_DUPLICATE);
        }
    }

    private void requireRetryOwner(Claim old, long actorId) {
        if (!Objects.equals(old.getClaimant().getId(), actorId)) throw missing();
        if (!RETRYABLE_STATUSES.contains(old.getStatus())) throw stateChanged();
    }

    private boolean cancellable(Claim claim) {
        if (claim.isOffice()) return canWithdrawOfficeRequest(claim);
        if ("APPROVED".equals(claim.getStatus())) {
            if (!revocable(claim)) return false;
            var window = appeals.handoverWindow(claim);
            return window == null || window.state() != P2pClaimAppealService.State.REVIEW_REQUIRED;
        }
        return "PENDING".equals(claim.getStatus())
                && !handovers.existsByClaimId(claim.getId())
                && routing.matches(claim, Set.of("OPEN", "RESERVED"));
    }

    static boolean canWithdrawOfficeRequest(Claim claim) {
        Post post = claim.getPost();
        return claim.isOffice() && "PENDING".equals(claim.getStatus())
                && "OFFICE".equals(post.getCustodyMode()) && post.getDeletedAt() == null
                && Set.of("OPEN", "RESERVED").contains(post.getStatus());
    }

    private Account activeActor(CustomUserDetails user) {
        if (user == null) throw new AppException(ErrorCode.UNAUTHORIZED);
        Account actor = accounts.findById(user.getId()).orElseThrow(() -> new AppException(ErrorCode.FORBIDDEN));
        entityManager.refresh(actor);
        CustomUserDetails current = new CustomUserDetails(actor);
        if (actor.getRole() == null || actor.getStatus() != AccountStatus.ACTIVE
                || !current.isAccountNonExpired() || !current.isAccountNonLocked()) throw new AppException(ErrorCode.FORBIDDEN);
        return actor;
    }

    private Account activeManager(CustomUserDetails user) {
        Account actor = activeActor(user);
        if (actor.getRole() != AccountRole.MANAGER) throw new AppException(ErrorCode.FORBIDDEN);
        return actor;
    }

    private Post post(long id) {
        if (id <= 0) throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        return posts.findById(id).orElseThrow(this::missing);
    }
    private Claim claim(long id) {
        Claim c = claims.findById(id).orElseThrow(this::missing);
        if (!"P2P".equals(c.getClaimType()) || c.getClaimant() == null) throw missing();
        return c;
    }
    private long claimPostId(long id) { return claims.findPostId(id).orElseThrow(this::missing); }
    private Post lockPost(long id) {
        Post post = posts.findForClaimUpdate(id).orElseThrow(this::missing);
        entityManager.refresh(post, LockModeType.PESSIMISTIC_WRITE);
        return post;
    }
    private Claim lockClaim(long id) {
        Claim claim = lockClaimForWorkflow(id);
        if (!"P2P".equals(claim.getClaimType()) || claim.getClaimant() == null) throw missing();
        return claim;
    }
    private Claim lockClaimForWorkflow(long id) {
        Claim claim = claims.findForUpdate(id).orElseThrow(this::missing);
        entityManager.refresh(claim, LockModeType.PESSIMISTIC_WRITE);
        return claim;
    }
    private void requireVersion(Claim claim, Long version) {
        if (version == null || version < 0) throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        if (claim.getVersion() != version) throw new AppException(ErrorCode.CLAIM_STALE);
    }
    private void validateSubmission(SubmitClaimRequest request) {
        if (request == null || request.description() == null || request.description().isBlank()
                || request.description().length() > 5000 || (request.evidenceNote() != null && request.evidenceNote().length() > 5000)) {
            throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        }
    }
    private String filter(String status) {
        if (status == null || !FILTERS.contains(status)) throw new AppException(ErrorCode.CLAIM_INPUT_INVALID);
        return status;
    }
    private PageRequest pageable(int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw new AppException(ErrorCode.POST_PAGINATION_INVALID);
        return PageRequest.of(page - 1, size);
    }
    private ClaimPageDto page(Page<Claim> result, int page, int size) {
        return page(result, page, size, Map.of());
    }
    private ClaimPageDto page(Page<Claim> result, int page, int size, Map<Long, String> officeStages) {
        Map<Long, String> thumbnails = new HashMap<>();
        Map<Long, String> disputeOutcomes = new HashMap<>();
        var p2pClaimIds = result.getContent().stream()
                .filter(c -> "P2P".equals(c.getClaimType())).map(Claim::getId).toList();
        if (!p2pClaimIds.isEmpty()) {
            for (Object[] outcome : claims.findLatestDisputeOutcomes(p2pClaimIds)) {
                disputeOutcomes.put(((Number) outcome[0]).longValue(), (String) outcome[1]);
            }
        }
        var postIds = result.getContent().stream().map(c -> c.getPost().getId()).distinct().toList();
        if (!postIds.isEmpty()) {
            // Load cover images together instead of querying each card separately.
            var images = entityManager.createQuery("""
                    select i from PostImage i where i.post.id in :postIds
                    and not exists (select earlier.id from PostImage earlier
                        where earlier.post.id=i.post.id and earlier.sortOrder < i.sortOrder)
                    """, PostImage.class).setParameter("postIds", postIds).getResultList();
            for (var image : images) {
                thumbnails.put(image.getPost().getId(), storage.readUrl(image.getStorageKey(), image.getImageUrl()));
            }
        }
        return new ClaimPageDto(result.getContent().stream().map(c -> new ClaimSummaryDto(c.getId(), c.getPost().getId(),
                c.getPost().getTitle(), name(c.getClaimant()), name(c.getPost().getAccount()), c.getStatus(),
                c.getCreatedAt(), c.getUpdatedAt(), c.getClaimType(), c.getCloseReason(),
                c.getDescription().substring(0, Math.min(c.getDescription().length(), 180)),
                thumbnails.get(c.getPost().getId()), disputeOutcomes.get(c.getId()), officeStages.get(c.getId()))).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }
    private String name(Account account) { return account.getFullName() == null || account.getFullName().isBlank() ? "Thành viên" : account.getFullName(); }
    private ClaimResultDto result(Claim claim) { return new ClaimResultDto(claim.getId(), claim.getPost().getId(), claim.getStatus(), claim.getVersion()); }
    private AppException missing() { return new AppException(ErrorCode.CLAIM_NOT_FOUND); }
    private AppException stateChanged() { return new AppException(ErrorCode.CLAIM_STATE_INVALID); }
    private String safeName(String name) {
        if (name == null) return null;
        String clean = name.replace('\\', '/'); clean = clean.substring(clean.lastIndexOf('/') + 1);
        return clean.length() > 255 ? clean.substring(clean.length() - 255) : clean;
    }
}
