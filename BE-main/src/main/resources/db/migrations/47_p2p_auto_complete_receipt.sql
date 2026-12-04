BEGIN;

ALTER TABLE p2p_handover ADD COLUMN IF NOT EXISTS confirmation_due_at TIMESTAMPTZ;
ALTER TABLE p2p_handover ADD COLUMN IF NOT EXISTS auto_completed_at TIMESTAMPTZ;
ALTER TABLE p2p_handover ADD COLUMN IF NOT EXISTS final_receipt_reminded_at TIMESTAMPTZ;
ALTER TABLE p2p_handover DROP CONSTRAINT IF EXISTS p2p_handover_check;
ALTER TABLE p2p_handover DROP CONSTRAINT IF EXISTS p2p_handover_completion_check;
ALTER TABLE p2p_handover ADD CONSTRAINT p2p_handover_completion_check CHECK ((
    (status = 'COMPLETED' AND confirmed_at IS NOT NULL
        AND ((confirmed_by IS NOT NULL AND auto_completed_at IS NULL)
          OR (confirmed_by IS NULL AND auto_completed_at = confirmed_at)))
    OR (status <> 'COMPLETED' AND confirmed_by IS NULL AND confirmed_at IS NULL AND auto_completed_at IS NULL)
) IS TRUE);
ALTER TABLE claim_activity ALTER COLUMN actor_id DROP NOT NULL;

CREATE INDEX IF NOT EXISTS idx_p2p_handover_confirmation_due
    ON p2p_handover(confirmation_due_at, handover_id)
    WHERE status = 'WAITING_CONFIRMATION' AND confirmation_due_at IS NOT NULL;

-- Give existing handovers the full response window when the feature is first enabled.
UPDATE p2p_handover h
SET confirmation_due_at = now() + interval '168 hours',
    receipt_reminded_at = NULL, final_receipt_reminded_at = NULL
FROM claim c JOIN post p ON p.post_id = c.post_id
WHERE c.claim_id = h.claim_id AND h.status = 'WAITING_CONFIRMATION'
    AND h.confirmation_due_at IS NULL AND c.status = 'APPROVED' AND c.claim_type = 'P2P'
    AND p.custody_mode = 'P2P' AND p.status = 'RESERVED' AND p.deleted_at IS NULL
    AND EXISTS (SELECT 1 FROM p2p_handover_evidence e WHERE e.handover_id = h.handover_id)
    AND COALESCE((
        SELECT d.action
        FROM p2p_handover_issue i JOIN report_decision d USING (report_id)
        WHERE i.handover_id = h.handover_id AND d.action IN ('HANDOVER_CONTINUE', 'HANDOVER_UNVERIFIED')
        ORDER BY d.decision_id DESC LIMIT 1
    ), '') <> 'HANDOVER_UNVERIFIED';

COMMIT;
