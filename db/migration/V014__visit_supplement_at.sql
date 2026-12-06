-- 0033：待补充超过三日再提醒。
-- 记录“要求补充”的时刻，提醒扫描据此给出三日宽限；补充提交后清空，下一轮重新计时。
ALTER TABLE visit ADD COLUMN supplement_at DATETIME(6) NULL AFTER overdue;
