-- C6 退养与回访、C7 消息与举报（说明书表7.37—表7.44）。
-- 字段与说明书一致；adoption、animal 由 D、C 的迁移创建，这里只保存领养编号引用，不加外键。
CREATE TABLE return_case (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 adoption_id BIGINT NOT NULL,
 reason VARCHAR(500) NOT NULL,
 state VARCHAR(32) NOT NULL DEFAULT 'PENDING',
 receiver_id BIGINT NULL,
 received_at DATETIME(6) NULL,
 version BIGINT NOT NULL DEFAULT 0,
 open_adoption_id BIGINT GENERATED ALWAYS AS (CASE WHEN state='PENDING' THEN adoption_id ELSE NULL END) STORED,
 UNIQUE KEY uq_return_open(open_adoption_id),
 FOREIGN KEY(receiver_id) REFERENCES account(id),
 INDEX idx_return_state(state,id),
 CHECK(state IN ('PENDING','CANCELLED','RECEIVED')),
 CHECK(version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE visit (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 adoption_id BIGINT NOT NULL,
 sequence_no SMALLINT NOT NULL,
 due_at DATETIME(6) NOT NULL,
 reviewer_id BIGINT NULL,
 overdue BOOLEAN NOT NULL DEFAULT FALSE,
 state VARCHAR(32) NOT NULL DEFAULT 'PLANNED',
 cancel_reason VARCHAR(500) NOT NULL DEFAULT '',
 version BIGINT NOT NULL DEFAULT 0,
 UNIQUE KEY uq_visit_sequence(adoption_id,sequence_no),
 FOREIGN KEY(reviewer_id) REFERENCES account(id),
 INDEX idx_visit_due(state,due_at,id),
 INDEX idx_visit_reviewer(reviewer_id,state,id),
 CHECK(sequence_no BETWEEN 1 AND 3),
 CHECK(state IN ('PLANNED','SUBMITTED','COMPLETED','NEEDS_SUPPLEMENT','CANCELLED')),
 CHECK(version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE visit_feedback (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 visit_id BIGINT NOT NULL,
 author_id BIGINT NOT NULL,
 detail VARCHAR(500) NOT NULL,
 -- 0034 要求 1～6 张附件；受控附件（表7.42）接入前先保存编号，接入后改为绑定。
 attachment_ids VARCHAR(200) NOT NULL,
 decision VARCHAR(32) NOT NULL DEFAULT '',
 opinion VARCHAR(500) NOT NULL DEFAULT '',
 submitted_at DATETIME(6) NOT NULL,
 replaces_id BIGINT NULL,
 FOREIGN KEY(visit_id) REFERENCES visit(id),
 FOREIGN KEY(author_id) REFERENCES account(id),
 FOREIGN KEY(replaces_id) REFERENCES visit_feedback(id),
 INDEX idx_feedback_visit(visit_id,id),
 CHECK(decision IN ('','COMPLETED','NEEDS_SUPPLEMENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE credit_event (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 animal_id BIGINT NOT NULL,
 adoption_id BIGINT NOT NULL,
 source_type VARCHAR(32) NOT NULL,
 source_id BIGINT NOT NULL,
 basis VARCHAR(500) NOT NULL,
 created_at DATETIME(6) NOT NULL,
 UNIQUE KEY uq_credit_source(source_type,source_id),
 FOREIGN KEY(user_id) REFERENCES account(id),
 INDEX idx_credit_user(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE decision (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 event_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 actor_id BIGINT NOT NULL,
 parent_id BIGINT NULL,
 state VARCHAR(32) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 created_at DATETIME(6) NOT NULL,
 FOREIGN KEY(event_id) REFERENCES credit_event(id),
 FOREIGN KEY(user_id) REFERENCES account(id),
 FOREIGN KEY(actor_id) REFERENCES account(id),
 FOREIGN KEY(parent_id) REFERENCES decision(id),
 INDEX idx_decision_user(user_id,id),
 CHECK(state IN ('REVIEW','LIMITED','CLEARED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE message (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 event_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 recipient_id BIGINT NOT NULL,
 summary VARCHAR(500) NOT NULL,
 read_at DATETIME(6) NULL,
 created_at DATETIME(6) NOT NULL,
 UNIQUE KEY uq_message_recipient(recipient_id,event_key),
 FOREIGN KEY(event_key) REFERENCES outbox_event(event_key),
 FOREIGN KEY(recipient_id) REFERENCES account(id),
 INDEX idx_message_inbox(recipient_id,read_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE report (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 reporter_id BIGINT NOT NULL,
 object_type VARCHAR(32) NOT NULL,
 object_id BIGINT NOT NULL,
 kind VARCHAR(32) NOT NULL,
 detail VARCHAR(500) NOT NULL,
 handler_id BIGINT NULL,
 resolution VARCHAR(32) NOT NULL DEFAULT '',
 reason VARCHAR(500) NOT NULL DEFAULT '',
 state VARCHAR(32) NOT NULL DEFAULT 'PENDING',
 version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME(6) NOT NULL,
 resolved_at DATETIME(6) NULL,
 FOREIGN KEY(reporter_id) REFERENCES account(id),
 FOREIGN KEY(handler_id) REFERENCES account(id),
 INDEX idx_report_queue(state,id),
 INDEX idx_report_object(object_type,object_id),
 CHECK(kind IN ('SPAM','ABUSE','PRIVACY','FALSE','OTHER')),
 CHECK(state IN ('PENDING','RESOLVED')),
 CHECK(resolution IN ('','KEEP','HIDE')),
 CHECK(version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
