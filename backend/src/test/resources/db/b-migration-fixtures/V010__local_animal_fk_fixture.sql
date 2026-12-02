-- 仅用于本地外键验证。This test resource is not a C module migration.
CREATE TABLE animal (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    type_id BIGINT NOT NULL,
    FOREIGN KEY (type_id) REFERENCES animal_type(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
