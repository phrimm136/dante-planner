UPDATE moderation_actions SET reason = '' WHERE reason IS NULL;

ALTER TABLE moderation_actions MODIFY COLUMN reason VARCHAR(500) NOT NULL DEFAULT '';
