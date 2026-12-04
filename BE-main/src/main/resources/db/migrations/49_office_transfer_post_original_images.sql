ALTER TABLE office_transfer_post_image ADD COLUMN IF NOT EXISTS original_storage_key TEXT;
CREATE INDEX IF NOT EXISTS idx_office_transfer_post_image_original_key
    ON office_transfer_post_image(original_storage_key) WHERE original_storage_key IS NOT NULL;

-- Backfill only when the saved public object still matches the same post image.
UPDATE office_transfer_post_image snapshot
SET original_storage_key = image.original_storage_key
FROM post_image image
WHERE image.post_image_id = snapshot.post_image_id
    AND image.storage_key = snapshot.storage_key
    AND snapshot.original_storage_key IS NULL
    AND image.original_storage_key IS NOT NULL;
