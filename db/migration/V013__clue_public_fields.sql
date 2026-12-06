-- Keep each clue's publication scope with the approved summary.
ALTER TABLE clue ADD COLUMN public_fields JSON NULL AFTER public_summary;

-- The earlier review code required summary approval before publishing.
-- Other legacy approvals cannot be reconstructed.
UPDATE clue
SET public_fields = JSON_ARRAY('publicSummary')
WHERE published_at IS NOT NULL AND public_summary IS NOT NULL
  AND state IN ('VERIFIED', 'PROCESSING', 'CLOSED');
