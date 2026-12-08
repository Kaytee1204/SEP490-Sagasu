package com.example.base.service.office;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * An item cannot move to office custody once the P2P handover has started: the finder has recorded
 * the handover (and a Manager has not cancelled it), or a handover issue is still open. The P2P case
 * must be finished in P2P first, so office staff never inherit its handover records or open reports.
 */
@Component
@RequiredArgsConstructor
public class P2pHandoverLock {

    /** SQL condition on a post aliased {@code p}; true while the P2P handover blocks office transfer. */
    public static final String LOCKED = """
         (exists(select 1 from p2p_handover lock_h join claim lock_c on lock_c.claim_id=lock_h.claim_id
                 where lock_c.post_id=p.post_id and lock_h.status<>'CANCELLED')
          or exists(select 1 from p2p_handover_issue lock_i join report lock_r on lock_r.report_id=lock_i.report_id
                 join claim lock_ic on lock_ic.claim_id=lock_r.claim_id
                 where lock_ic.post_id=p.post_id and lock_r.status in ('OPEN','IN_REVIEW'))) """;

    private final JdbcTemplate jdbc;

    public boolean locked(long postId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from post p where p.post_id=? and " + LOCKED + ")", Boolean.class, postId));
    }
}
