-- fk_comment_planner needs an index leading with planner_id at every moment, so the comments
-- index is added in the same ALTER that drops its predecessor.
ALTER TABLE notifications
    DROP INDEX idx_notification_public_id,
    DROP INDEX idx_notifications_user_read,
    DROP INDEX idx_notifications_user_deleted_read_created,
    DROP INDEX idx_notifications_created,
    DROP INDEX idx_notifications_planner,
    ADD INDEX idx_notifications_read_at (read_at),
    ALGORITHM = INPLACE, LOCK = NONE;

ALTER TABLE users
    DROP INDEX idx_users_banned_at,
    DROP INDEX idx_users_username_keyword,
    DROP INDEX idx_users_username_suffix_deleted,
    DROP INDEX idx_users_deleted_at,
    ALGORITHM = INPLACE, LOCK = NONE;

ALTER TABLE moderation_actions
    DROP INDEX idx_moderation_target_type,
    DROP INDEX idx_moderation_type,
    ALGORITHM = INPLACE, LOCK = NONE;

ALTER TABLE planner_comments
    ADD INDEX idx_comment_planner_created (planner_id, created_at),
    DROP INDEX idx_comment_planner,
    ALGORITHM = INPLACE, LOCK = NONE;

ALTER TABLE user_settings
    ADD INDEX idx_user_settings_publication_fanout (notify_new_publications, user_id),
    ALGORITHM = INPLACE, LOCK = NONE;

DROP TABLE IF EXISTS planner_views;
DROP TABLE IF EXISTS planner_bookmarks;
