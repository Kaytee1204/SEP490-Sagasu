package com.example.base.service.handover;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class P2pReceiptAutoCompletion {
    private final JdbcTemplate jdbc;
    private final P2pHandoverService handovers;

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void completeDueReceipts() {
        var due = jdbc.queryForList("""
            select h.claim_id from p2p_handover h join claim c using (claim_id)
            join post p on p.post_id = c.post_id
            where h.status = 'WAITING_CONFIRMATION' and h.confirmation_due_at <= now()
                and c.status = 'APPROVED' and c.claim_type = 'P2P'
                and p.custody_mode = 'P2P' and p.status = 'RESERVED' and p.deleted_at is null
                and p.post_type = 'FOUND' and p.moderation_status = 'VISIBLE'
                and not exists (select 1 from item_receipt receipt where receipt.post_id = p.post_id)
                and exists (select 1 from p2p_handover_evidence e where e.handover_id = h.handover_id)
                and not exists (select 1 from report_hold hold where hold.post_id = p.post_id and hold.released_at is null)
                and not exists (
                    select 1 from p2p_handover_issue issue join report r using (report_id)
                    where issue.handover_id = h.handover_id and r.status in ('OPEN', 'IN_REVIEW')
                )
            order by h.confirmation_due_at, h.handover_id limit 100
            """, Long.class);
        for (long claimId : due) {
            try {
                handovers.completeExpiredReceipt(claimId);
            } catch (RuntimeException failure) {
                log.warn("Could not auto-complete P2P handover for claim {}", claimId, failure);
            }
        }
    }
}
