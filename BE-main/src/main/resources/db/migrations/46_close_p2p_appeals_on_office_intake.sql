BEGIN;
SET LOCAL lock_timeout = '10s';

CREATE OR REPLACE FUNCTION close_p2p_appeals_on_office_intake(item_post_id bigint, intake_actor_id bigint)
RETURNS TABLE(closed_report_id bigint, reporter_id bigint, closure_note text)
LANGUAGE plpgsql AS $$
DECLARE
    entry record;
    note constant text := 'Văn phòng đã tiếp nhận món đồ. Vòng xét duyệt P2P đã kết thúc và văn phòng sẽ xét duyệt các hồ sơ còn hợp lệ.';
BEGIN
    PERFORM 1 FROM post WHERE post_id = item_post_id AND custody_mode = 'OFFICE' FOR UPDATE;
    IF NOT FOUND THEN
        RETURN;
    END IF;

    FOR entry IN
        SELECT r.report_id, r.reporter_id, r.status
        FROM report r JOIN p2p_claim_appeal appeal USING (report_id)
        JOIN p2p_claim_approval approval USING (approval_id)
        JOIN claim chosen ON chosen.claim_id = approval.approved_claim_id
        WHERE chosen.post_id = item_post_id AND approval.custody_mode = 'P2P'
            AND r.status IN ('OPEN', 'IN_REVIEW')
        ORDER BY r.report_id FOR UPDATE OF r
    LOOP
        UPDATE report SET status = 'RESOLVED', resolution_note = note,
            resolved_by = intake_actor_id, resolved_at = now(), version = version + 1, updated_at = now()
        WHERE report_id = entry.report_id;

        INSERT INTO report_activity(report_id, actor_id, action, from_status, to_status, public_note)
        VALUES (entry.report_id, intake_actor_id, 'APPEAL_OFFICE_TRANSFER', entry.status, 'RESOLVED', note);

        INSERT INTO report_decision(report_id, actor_id, action, conclusion, basis)
        VALUES (entry.report_id, intake_actor_id, 'APPEAL_OFFICE_TRANSFER', note, 'Văn phòng đã xác nhận tiếp nhận đồ.');

        UPDATE report_inquiry SET closed_at = now()
        WHERE report_id = entry.report_id AND responded_at IS NULL AND closed_at IS NULL;

        UPDATE report_hold SET released_at = now()
        WHERE report_id = entry.report_id AND released_at IS NULL;

        RETURN QUERY SELECT entry.report_id, entry.reporter_id, note;
    END LOOP;
END $$;

-- Finish open P2P appeals from transfers completed before this rule was added.
WITH received AS (
    SELECT DISTINCT ON (p.post_id) p.post_id, receipt.received_by
    FROM report r JOIN p2p_claim_appeal appeal USING (report_id)
    JOIN p2p_claim_approval approval USING (approval_id)
    JOIN claim chosen ON chosen.claim_id = approval.approved_claim_id
    JOIN post p ON p.post_id = chosen.post_id
    JOIN item_receipt receipt ON receipt.post_id = p.post_id
    WHERE p.custody_mode = 'OFFICE' AND approval.custody_mode = 'P2P'
        AND r.status IN ('OPEN', 'IN_REVIEW') AND receipt.received_by IS NOT NULL
    ORDER BY p.post_id, receipt.item_receipt_id DESC
)
INSERT INTO notification(recipient_id, type, channel, title, content, target_url, is_read, created_at)
SELECT closed.reporter_id, 'REPORT_RESOLVED', 'IN_APP', 'Tranh chấp đã kết thúc · Văn phòng tiếp nhận',
    closed.closure_note, '/bao-cao/' || closed.closed_report_id || '#ket-qua', false, now()
FROM received CROSS JOIN LATERAL close_p2p_appeals_on_office_intake(received.post_id, received.received_by) closed
JOIN accounts reporter ON reporter.id = closed.reporter_id AND reporter.status = 'ACTIVE'
LEFT JOIN notification_preference pref ON pref.account_id = closed.reporter_id
WHERE coalesce(pref.in_app_enabled, true);

COMMIT;
