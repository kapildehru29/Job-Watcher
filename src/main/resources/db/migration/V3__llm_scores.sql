-- The full structured answer from the LLM (matched/missing skills, seniority fit, ...).
-- score and reason stay as plain columns because the notifier and queries use them.
ALTER TABLE job_scores ADD COLUMN details JSONB;
ALTER TABLE job_scores ADD COLUMN model   TEXT;
