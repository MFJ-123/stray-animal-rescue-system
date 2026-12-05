-- Requires the registered account and clue tables.
-- All DATETIME(6) values are supplied by the application in UTC.
CREATE TABLE rescue_task (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    clue_id BIGINT NOT NULL,
    owner_id BIGINT NULL,
    state VARCHAR(32) NOT NULL,
    collaborator_limit SMALLINT NOT NULL,
    action_area VARCHAR(500) NOT NULL,
    action_detail VARCHAR(500) NOT NULL,
    priority VARCHAR(20) NOT NULL DEFAULT 'NORMAL',
    result_kind VARCHAR(32) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    open_since DATETIME(6) NULL,
    reminded_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL,
    open_clue_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('OPEN', 'CLAIMED', 'IN_PROGRESS', 'PENDING_ACCEPTANCE')
             THEN clue_id ELSE NULL END
    ) STORED,
    CONSTRAINT fk_rescue_task_clue FOREIGN KEY (clue_id) REFERENCES clue(id),
    CONSTRAINT fk_rescue_task_owner FOREIGN KEY (owner_id) REFERENCES account(id),
    CONSTRAINT ck_rescue_task_state CHECK (
        state IN ('OPEN', 'CLAIMED', 'IN_PROGRESS', 'PENDING_ACCEPTANCE', 'COMPLETED', 'CANCELLED')
    ),
    CONSTRAINT ck_rescue_task_limit CHECK (collaborator_limit BETWEEN 0 AND 5),
    CONSTRAINT ck_rescue_task_open CHECK (state <> 'OPEN' OR (owner_id IS NULL AND open_since IS NOT NULL)),
    CONSTRAINT ck_rescue_task_assigned CHECK (
        state NOT IN ('CLAIMED', 'IN_PROGRESS', 'PENDING_ACCEPTANCE') OR owner_id IS NOT NULL
    ),
    CONSTRAINT ck_rescue_task_version CHECK (version >= 0),
    UNIQUE KEY uq_rescue_task_open_clue (open_clue_id),
    INDEX ix_rescue_task_owner (owner_id, state, id),
    INDEX ix_rescue_task_clue (clue_id, state, id),
    INDEX ix_rescue_task_remind (state, reminded_at, open_since, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE participant (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    state VARCHAR(32) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6) NULL,
    reason VARCHAR(500) NULL,
    active_user_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN state IN ('PENDING', 'ACTIVE') THEN user_id ELSE NULL END
    ) STORED,
    CONSTRAINT fk_participant_task FOREIGN KEY (task_id) REFERENCES rescue_task(id),
    CONSTRAINT fk_participant_user FOREIGN KEY (user_id) REFERENCES account(id),
    CONSTRAINT ck_participant_state CHECK (
        state IN ('PENDING', 'ACTIVE', 'WITHDRAWN', 'EXITED', 'CLOSED', 'ENDED')
    ),
    CONSTRAINT ck_participant_version CHECK (version >= 0),
    UNIQUE KEY uq_participant_active_user (task_id, active_user_id),
    INDEX ix_participant_task_state (task_id, state, id),
    INDEX ix_participant_user_state (user_id, state, task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE task_progress (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    kind VARCHAR(32) NOT NULL,
    detail VARCHAR(500) NOT NULL,
    confirmed BOOLEAN NOT NULL DEFAULT FALSE,
    public_note VARCHAR(500) NULL,
    result_kind VARCHAR(32) NULL,
    missing_reason VARCHAR(500) NULL,
    animal_ids_snapshot JSON NULL,
    recipient_ids_snapshot JSON NULL,
    replaces_id BIGINT NULL,
    result_entry_id BIGINT NULL,
    previous_owner_id BIGINT NULL,
    next_owner_id BIGINT NULL,
    task_version_before BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_task_progress_task FOREIGN KEY (task_id) REFERENCES rescue_task(id),
    CONSTRAINT fk_task_progress_actor FOREIGN KEY (actor_id) REFERENCES account(id),
    CONSTRAINT fk_task_progress_replaces FOREIGN KEY (replaces_id) REFERENCES task_progress(id),
    CONSTRAINT fk_task_progress_result FOREIGN KEY (result_entry_id) REFERENCES task_progress(id),
    CONSTRAINT ck_task_progress_animals CHECK (JSON_TYPE(animal_ids_snapshot) = 'ARRAY'),
    CONSTRAINT ck_task_progress_recipients CHECK (JSON_TYPE(recipient_ids_snapshot) = 'ARRAY'),
    INDEX ix_task_progress_history (task_id, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE task_animal (
    task_id BIGINT NOT NULL,
    animal_id BIGINT NOT NULL,
    PRIMARY KEY (task_id, animal_id),
    INDEX ix_task_animal_animal (animal_id, task_id),
    CONSTRAINT fk_task_animal_task FOREIGN KEY (task_id) REFERENCES rescue_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
