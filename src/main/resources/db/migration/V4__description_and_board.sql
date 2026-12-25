-- Full job text (from the Workday detail API) and the real posting date.
ALTER TABLE jobs ADD COLUMN description TEXT;
ALTER TABLE jobs ADD COLUMN posted_date DATE;

-- One place to look: every scored job with its score and apply link, best first.
-- Rows scored by the old stub (no model recorded) are left out.
CREATE VIEW job_board AS
SELECT s.score,
       s.details ->> 'seniorityFit' AS seniority,
       j.title,
       j.portal    AS company,
       j.location,
       j.posted_date,
       j.url       AS apply_link,
       s.reason,
       s.details -> 'matchedSkills' AS matched_skills,
       s.details -> 'missingSkills' AS missing_skills,
       s.scored_at
FROM job_scores s
JOIN jobs j ON j.id = s.job_id
WHERE s.model IS NOT NULL;
