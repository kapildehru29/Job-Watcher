-- One-time catch-up, because the first run of each portal used to score nothing.
-- Jobs already saved as BASELINE that are in Bengaluru, were posted in the last 3 days and
-- have a suitable title now count as new candidates. They wait for a description, then are scored.
UPDATE jobs SET status = 'NEW', passed_filter = TRUE, published_at = NULL
WHERE status = 'BASELINE'
  AND passed_filter
  AND posted_date >= CURRENT_DATE - 3
  AND location ~* 'bengaluru|bangalore'
  AND title !~* '\m(principal|staff|lead|architect|vice president|head|distinguished|fellow|director|manager|intern|internship)\M'
  AND NOT EXISTS (SELECT 1 FROM job_scores s WHERE s.job_id = jobs.id);

-- Unsent candidates from the old, wider location list (Pune, Remote, ...) are dropped.
UPDATE jobs SET passed_filter = FALSE
WHERE status = 'NEW' AND passed_filter AND published_at IS NULL
  AND location !~* 'bengaluru|bangalore|^\d+ locations$';
