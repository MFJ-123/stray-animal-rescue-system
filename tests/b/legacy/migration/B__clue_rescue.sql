-- D assigns the Flyway version after the account migration is registered.
CREATE TABLE clue (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, reporter_id BIGINT NOT NULL,
 species VARCHAR(32) NOT NULL, region VARCHAR(100) NOT NULL, detail_location VARCHAR(500) NOT NULL,
 found_at DATETIME(6) NOT NULL, description VARCHAR(500) NOT NULL, state VARCHAR(32) NOT NULL,
 version INT NOT NULL DEFAULT 0, master_id BIGINT, public_summary VARCHAR(500), priority VARCHAR(20) NOT NULL,
 outcome VARCHAR(32), created_at DATETIME(6) NOT NULL, published_at DATETIME(6), updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY (master_id) REFERENCES clue(id), FOREIGN KEY (reporter_id) REFERENCES account(id)
);
CREATE INDEX ix_clue_region_found ON clue(region, found_at);
CREATE TABLE clue_follow (
 clue_id BIGINT NOT NULL, user_id BIGINT NOT NULL, PRIMARY KEY(clue_id,user_id),
 FOREIGN KEY(clue_id) REFERENCES clue(id), FOREIGN KEY(user_id) REFERENCES account(id)
);
CREATE TABLE clue_history (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, clue_id BIGINT NOT NULL, actor_id BIGINT NOT NULL,
 action VARCHAR(40) NOT NULL, note VARCHAR(1000) NOT NULL, created_at DATETIME(6) NOT NULL,
 FOREIGN KEY(clue_id) REFERENCES clue(id)
);
CREATE TABLE rescue_task (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, clue_id BIGINT NOT NULL, region VARCHAR(100) NOT NULL,
 instructions VARCHAR(500) NOT NULL, priority VARCHAR(20) NOT NULL, collaborator_limit SMALLINT NOT NULL,
 state VARCHAR(32) NOT NULL, owner_id BIGINT, version INT NOT NULL DEFAULT 0,
 active_clue_id BIGINT GENERATED ALWAYS AS (CASE WHEN state NOT IN ('COMPLETED','CANCELLED') THEN clue_id ELSE NULL END),
 UNIQUE(active_clue_id), created_at DATETIME(6) NOT NULL, open_since DATETIME(6) NOT NULL, reminded_at DATETIME(6),
 completed_at DATETIME(6), updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), FOREIGN KEY(clue_id) REFERENCES clue(id), FOREIGN KEY(owner_id) REFERENCES account(id),
 CHECK(collaborator_limit BETWEEN 0 AND 5)
);
CREATE INDEX ix_rescue_owner ON rescue_task(owner_id,state);
CREATE INDEX ix_rescue_reminder ON rescue_task(state,reminded_at,open_since);
CREATE TABLE participant (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, task_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL, state VARCHAR(20) NOT NULL, version INT NOT NULL DEFAULT 0,
 active_user BIGINT GENERATED ALWAYS AS (CASE WHEN state IN ('PENDING','ACTIVE') THEN user_id ELSE NULL END),
 UNIQUE(task_id,active_user), reason VARCHAR(500), created_at DATETIME(6) NOT NULL, ended_at DATETIME(6),
 FOREIGN KEY(task_id) REFERENCES rescue_task(id), FOREIGN KEY(user_id) REFERENCES account(id)
);
CREATE TABLE task_entry (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, task_id BIGINT NOT NULL, actor_id BIGINT NOT NULL, action VARCHAR(32) NOT NULL,
 note VARCHAR(1000) NOT NULL, confirmed SMALLINT NOT NULL, replaces_id BIGINT, result_kind VARCHAR(32),
 no_record_reason VARCHAR(500), public_note VARCHAR(500), created_at DATETIME(6) NOT NULL,
 FOREIGN KEY(task_id) REFERENCES rescue_task(id), FOREIGN KEY(replaces_id) REFERENCES task_entry(id)
);
CREATE TABLE task_animal (
 task_id BIGINT NOT NULL, animal_id BIGINT NOT NULL, PRIMARY KEY(task_id,animal_id),
 FOREIGN KEY(task_id) REFERENCES rescue_task(id)
);
