-- Rows saved before posted_date existed: estimate it from Workday's "Posted 3 Days Ago"
-- text, counted from when we first saw the job. "30+ Days Ago" becomes 31 days.
UPDATE jobs SET posted_date = CASE
    WHEN posted_on ILIKE '%today%'     THEN first_seen_at::date
    WHEN posted_on ILIKE '%yesterday%' THEN first_seen_at::date - 1
    ELSE first_seen_at::date
         - (substring(posted_on FROM '(\d+)')::int + CASE WHEN posted_on LIKE '%+%' THEN 1 ELSE 0 END)
    END
WHERE posted_date IS NULL
  AND (posted_on ILIKE '%today%' OR posted_on ILIKE '%yesterday%' OR posted_on ~* '\d+\+?\s*days? ago');
