-- C4 动物档案与照护：动物类型、档案、照护记录、照护交接、条件版本、死亡报告与受控附件。
-- 编号由 D 统一登记；本迁移只新增 C 负责的表，不修改 V001—V005 已执行结构。

CREATE TABLE animal_type (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 code VARCHAR(24) NOT NULL,
 name VARCHAR(40) NOT NULL,
 active BOOLEAN NOT NULL DEFAULT TRUE,
 UNIQUE KEY uq_animal_type_code(code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO animal_type(code,name,active) VALUES ('DOG','犬',TRUE),('CAT','猫',TRUE),('OTHER','其他',TRUE);

CREATE TABLE animal (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 type_id BIGINT NOT NULL,
 keeper_id BIGINT NULL,
 name VARCHAR(80) NOT NULL,
 sex VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
 birth_date DATE NULL,
 age_estimate VARCHAR(80) NOT NULL DEFAULT '',
 traits VARCHAR(500) NOT NULL DEFAULT '',
 source VARCHAR(200) NOT NULL,
 state VARCHAR(32) NOT NULL,
 death_pending BOOLEAN NOT NULL DEFAULT FALSE,
 death_confirmed BOOLEAN NOT NULL DEFAULT FALSE,
 version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME(6) NOT NULL,
 updated_at DATETIME(6) NOT NULL,
 archived_at DATETIME(6) NULL,
 archive_reason VARCHAR(500) NULL,
 CONSTRAINT fk_animal_type FOREIGN KEY(type_id) REFERENCES animal_type(id),
 CONSTRAINT fk_animal_keeper FOREIGN KEY(keeper_id) REFERENCES account(id),
 INDEX idx_animal_state(state,id),
 INDEX idx_animal_keeper(keeper_id,state),
 INDEX idx_animal_type(type_id,state),
 CONSTRAINT ck_animal_state CHECK(state IN ('CARE','AVAILABLE','RESERVED','ADOPTED','PAUSED','ARCHIVED')),
 CONSTRAINT ck_animal_sex CHECK(sex IN ('MALE','FEMALE','UNKNOWN')),
 CONSTRAINT ck_animal_version CHECK(version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE care_log (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 animal_id BIGINT NOT NULL,
 author_id BIGINT NOT NULL,
 occurred_on DATE NOT NULL,
 kind VARCHAR(16) NOT NULL,
 detail VARCHAR(500) NOT NULL,
 source VARCHAR(500) NOT NULL DEFAULT '',
 replaces_id BIGINT NULL,
 created_at DATETIME(6) NOT NULL,
 CONSTRAINT fk_care_log_animal FOREIGN KEY(animal_id) REFERENCES animal(id),
 CONSTRAINT fk_care_log_author FOREIGN KEY(author_id) REFERENCES account(id),
 CONSTRAINT fk_care_log_replaces FOREIGN KEY(replaces_id) REFERENCES care_log(id),
 INDEX idx_care_log_timeline(animal_id,occurred_on,id),
 CONSTRAINT ck_care_log_kind CHECK(kind IN ('CARE','VISIT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE care_transfer (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 animal_id BIGINT NOT NULL,
 from_id BIGINT NOT NULL,
 to_id BIGINT NOT NULL,
 state VARCHAR(16) NOT NULL,
 from_at DATETIME(6) NULL,
 to_at DATETIME(6) NULL,
 reason VARCHAR(500) NULL,
 version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME(6) NOT NULL,
 reminded_at DATETIME(6) NULL,
 open_animal_id BIGINT GENERATED ALWAYS AS (CASE WHEN state='PENDING' THEN animal_id ELSE NULL END) STORED,
 CONSTRAINT fk_care_transfer_animal FOREIGN KEY(animal_id) REFERENCES animal(id),
 CONSTRAINT fk_care_transfer_from FOREIGN KEY(from_id) REFERENCES account(id),
 CONSTRAINT fk_care_transfer_to FOREIGN KEY(to_id) REFERENCES account(id),
 UNIQUE KEY uq_care_transfer_open(open_animal_id),
 INDEX idx_care_transfer_animal(animal_id,created_at),
 INDEX idx_care_transfer_pending(state,created_at),
 CONSTRAINT ck_care_transfer_state CHECK(state IN ('PENDING','CONFIRMED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE terms_version (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 animal_id BIGINT NOT NULL,
 revision BIGINT NOT NULL,
 content TEXT NOT NULL,
 traits VARCHAR(500) NOT NULL,
 care_notes VARCHAR(500) NOT NULL,
 public_photos VARCHAR(200) NOT NULL,
 publisher_id BIGINT NOT NULL,
 published_at DATETIME(6) NOT NULL,
 CONSTRAINT fk_terms_animal FOREIGN KEY(animal_id) REFERENCES animal(id),
 CONSTRAINT fk_terms_publisher FOREIGN KEY(publisher_id) REFERENCES account(id),
 UNIQUE KEY uq_terms_revision(animal_id,revision),
 INDEX idx_terms_animal(animal_id,published_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE death_report (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 animal_id BIGINT NOT NULL,
 reporter_id BIGINT NOT NULL,
 occurred_at DATETIME(6) NOT NULL,
 fact VARCHAR(500) NOT NULL,
 conclusion VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 basis VARCHAR(500) NOT NULL DEFAULT '',
 reviewer_id BIGINT NULL,
 reviewed_at DATETIME(6) NULL,
 created_at DATETIME(6) NOT NULL,
 CONSTRAINT fk_death_animal FOREIGN KEY(animal_id) REFERENCES animal(id),
 CONSTRAINT fk_death_reporter FOREIGN KEY(reporter_id) REFERENCES account(id),
 CONSTRAINT fk_death_reviewer FOREIGN KEY(reviewer_id) REFERENCES account(id),
 INDEX idx_death_animal(animal_id,created_at),
 CONSTRAINT ck_death_conclusion CHECK(conclusion IN ('PENDING','CONFIRMED','REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE attachment (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 owner_id BIGINT NOT NULL,
 object_type VARCHAR(32) NULL,
 object_id BIGINT NULL,
 storage_key VARCHAR(191) NOT NULL,
 public_key VARCHAR(191) NULL,
 size_bytes BIGINT NOT NULL,
 media_type VARCHAR(80) NOT NULL,
 created_at DATETIME(6) NOT NULL,
 bound_at DATETIME(6) NULL,
 CONSTRAINT fk_attachment_owner FOREIGN KEY(owner_id) REFERENCES account(id),
 UNIQUE KEY uq_attachment_storage(storage_key),
 INDEX idx_attachment_object(object_type,object_id),
 INDEX idx_attachment_owner(owner_id,created_at),
 INDEX idx_attachment_draft(bound_at,created_at),
 CONSTRAINT ck_attachment_size CHECK(size_bytes > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
