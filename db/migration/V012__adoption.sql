-- C5 领养申请与交接（D 负责）。编号由 D 统一登记，见 docs/迁移登记.csv。
-- 动物归 C 包所有，本包只保存 animal_id 引用，不建跨包外键。
CREATE TABLE adoption_application (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    animal_id BIGINT NOT NULL,
    applicant_id BIGINT NOT NULL,
    material VARCHAR(1000) NOT NULL,
    state VARCHAR(20) NOT NULL,
    reviewer_id BIGINT NULL,
    decision_note VARCHAR(500) NOT NULL DEFAULT '',
    condition_version BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_application_applicant FOREIGN KEY (applicant_id) REFERENCES account (id),
    CONSTRAINT chk_application_state CHECK (state IN
        ('SUBMITTED','UNDER_REVIEW','RESERVED','REJECTED','CANCELLED','TERMINATED','COMPLETED')),
    INDEX idx_application_animal (animal_id, state),
    INDEX idx_application_applicant (applicant_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE adoption_application_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    application_id BIGINT NOT NULL,
    reviewer_id BIGINT NOT NULL,
    action VARCHAR(16) NOT NULL,
    note VARCHAR(500) NOT NULL DEFAULT '',
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_review_application FOREIGN KEY (application_id) REFERENCES adoption_application (id),
    CONSTRAINT fk_review_reviewer FOREIGN KEY (reviewer_id) REFERENCES account (id),
    CONSTRAINT chk_review_action CHECK (action IN ('APPROVE','REJECT','NEED_INFO','TERMINATE')),
    INDEX idx_review_application (application_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 一只动物同一时刻只能有一份有效预留：active_key 为 'ACTIVE'，释放后置 NULL。
-- MySQL 的唯一索引允许多个 NULL，因此无需 PostgreSQL 的部分索引。
CREATE TABLE adoption_reservation (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    application_id BIGINT NOT NULL,
    animal_id BIGINT NOT NULL,
    reserved_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    released_at DATETIME(6) NULL,
    release_reason VARCHAR(24) NULL,
    active_key VARCHAR(8) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_reservation_application UNIQUE (application_id),
    CONSTRAINT uk_reservation_active UNIQUE (animal_id, active_key),
    CONSTRAINT fk_reservation_application FOREIGN KEY (application_id) REFERENCES adoption_application (id),
    CONSTRAINT chk_reservation_reason CHECK (release_reason IS NULL OR release_reason IN
        ('EXPIRED','WITHDRAWN','TERMINATED','HANDED_OVER','ADMIN_RELEASED')),
    INDEX idx_reservation_expiry (active_key, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE adoption_handover (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    reservation_id BIGINT NOT NULL,
    application_id BIGINT NOT NULL,
    animal_id BIGINT NOT NULL,
    applicant_id BIGINT NOT NULL,
    adopter_confirmed_at DATETIME(6) NULL,
    staff_confirmed_at DATETIME(6) NULL,
    staff_id BIGINT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_handover_reservation UNIQUE (reservation_id),
    CONSTRAINT fk_handover_reservation FOREIGN KEY (reservation_id) REFERENCES adoption_reservation (id),
    CONSTRAINT fk_handover_application FOREIGN KEY (application_id) REFERENCES adoption_application (id),
    CONSTRAINT chk_handover_state CHECK (state IN ('PENDING','DONE','CANCELLED')),
    INDEX idx_handover_pending (state, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 一只动物同时只能有一条在用领养（adoption_key='ACTIVE'），结束后置 NULL 以保留历史。
CREATE TABLE adoption (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    animal_id BIGINT NOT NULL,
    applicant_id BIGINT NOT NULL,
    handover_id BIGINT NOT NULL,
    adopted_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6) NULL,
    end_reason VARCHAR(24) NULL,
    adoption_key VARCHAR(8) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uk_adoption_handover UNIQUE (handover_id),
    CONSTRAINT uk_adoption_active UNIQUE (animal_id, adoption_key),
    CONSTRAINT fk_adoption_handover FOREIGN KEY (handover_id) REFERENCES adoption_handover (id),
    CONSTRAINT chk_adoption_reason CHECK (end_reason IS NULL OR end_reason IN ('RETURNED','DECEASED','ADMIN_ENDED')),
    INDEX idx_adoption_applicant (applicant_id, adopted_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE adoption_condition_ack (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    application_id BIGINT NOT NULL,
    condition_version BIGINT NOT NULL,
    acknowledged_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_ack_version UNIQUE (application_id, condition_version),
    CONSTRAINT fk_ack_application FOREIGN KEY (application_id) REFERENCES adoption_application (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
