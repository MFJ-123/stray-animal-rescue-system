-- Apply after both task_animal and the registered C animal table exist.
ALTER TABLE task_animal
    ADD CONSTRAINT fk_task_animal_animal
    FOREIGN KEY (animal_id) REFERENCES animal(id);
