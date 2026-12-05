-- Requires the registered account and animal_type tables.
-- All DATETIME(6) values are supplied by the application in UTC.
CREATE TABLE clue (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    reporter_id BIGINT NOT NULL,
    type_id BIGINT NOT NULL,
    master_id BIGINT NULL,
    region VARCHAR(32) NOT NULL,
    detail_location VARCHAR(500) NOT NULL,
    found_at DATETIME(6) NOT NULL,
    description VARCHAR(500) NOT NULL,
    state VARCHAR(32) NOT NULL,
    outcome VARCHAR(32) NULL,
    public_summary VARCHAR(500) NULL,
    priority VARCHAR(20) NOT NULL DEFAULT 'NORMAL',
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    published_at DATETIME(6) NULL,
    closed_at DATETIME(6) NULL,
    CONSTRAINT fk_clue_reporter FOREIGN KEY (reporter_id) REFERENCES account(id),
    CONSTRAINT fk_clue_type FOREIGN KEY (type_id) REFERENCES animal_type(id),
    CONSTRAINT fk_clue_master FOREIGN KEY (master_id) REFERENCES clue(id),
    CONSTRAINT ck_clue_state CHECK (
        state IN ('PENDING_REVIEW', 'NEEDS_INFO', 'VERIFIED', 'PROCESSING',
                  'CLOSED', 'MERGED', 'WITHDRAWN', 'REJECTED')
    ),
    CONSTRAINT ck_clue_version CHECK (version >= 0),
    INDEX ix_clue_candidate (region, found_at, id),
    INDEX ix_clue_public (state, published_at, id),
    INDEX ix_clue_public_updated (state, updated_at, id),
    INDEX ix_clue_master (master_id, id),
    INDEX ix_clue_reporter (reporter_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE clue_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    clue_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    action VARCHAR(32) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    replaces_id BIGINT NULL,
    related_task_id BIGINT NULL,
    CONSTRAINT fk_clue_review_clue FOREIGN KEY (clue_id) REFERENCES clue(id),
    CONSTRAINT fk_clue_review_actor FOREIGN KEY (actor_id) REFERENCES account(id),
    CONSTRAINT fk_clue_review_replaces FOREIGN KEY (replaces_id) REFERENCES clue_review(id),
    INDEX ix_clue_review_history (clue_id, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE clue_follow (
    clue_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (clue_id, user_id),
    CONSTRAINT fk_clue_follow_clue FOREIGN KEY (clue_id) REFERENCES clue(id),
    CONSTRAINT fk_clue_follow_user FOREIGN KEY (user_id) REFERENCES account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
