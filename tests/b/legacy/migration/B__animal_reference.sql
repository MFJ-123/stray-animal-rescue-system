-- Register after C creates animal and B creates task_animal.
ALTER TABLE task_animal ADD CONSTRAINT fk_task_animal_animal FOREIGN KEY(animal_id) REFERENCES animal(id);
