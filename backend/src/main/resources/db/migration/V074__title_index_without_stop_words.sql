-- A table rebuild stores the session's innodb_ft_enable_stopword in the table's FULLTEXT index;
-- a drop and add of the index in one ALTER keeps the stored value instead.
-- A replica rebuilds with its own server setting, not with this session's.
SET @stopword_before_title_index = @@SESSION.innodb_ft_enable_stopword;

SET SESSION innodb_ft_enable_stopword = OFF;

ALTER TABLE planner_catalog FORCE;

SET SESSION innodb_ft_enable_stopword = @stopword_before_title_index;
