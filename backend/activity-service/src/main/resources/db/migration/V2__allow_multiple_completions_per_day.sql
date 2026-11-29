-- Per-day targets (e.g. drink water 3×/day) need several completions on the same date,
-- so the one-completion-per-day uniqueness no longer holds.
ALTER TABLE habit_completions DROP CONSTRAINT IF EXISTS uq_completion_per_day;

-- Keeps the per-day count lookups (count/group-by habit_id, completion_date) fast.
CREATE INDEX IF NOT EXISTS ix_completions_habit_date ON habit_completions(habit_id, completion_date);
