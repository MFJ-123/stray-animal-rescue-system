-- SAR-SYS-0034 要求提交反馈时保存“反馈版本”并在应答里返回：首次提交为 1，每次被要求补充后重新提交再加一。
-- 旧反馈保留（visit_feedback.replaces_id 指向上一条），版本列只记录该条自己的序号，不回填历史数据。
ALTER TABLE visit_feedback ADD COLUMN version INT NOT NULL DEFAULT 1 AFTER detail;
