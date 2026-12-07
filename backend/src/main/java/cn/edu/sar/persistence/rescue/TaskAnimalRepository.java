package cn.edu.sar.persistence.rescue;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TaskAnimalRepository {
    public record Link(long taskId, long animalId) {}

    private final JdbcClient jdbc;

    public List<Long> openTaskIds(long animalId) {
        return jdbc.sql("""
            SELECT t.id FROM rescue_task t JOIN task_animal a ON a.task_id=t.id
            WHERE a.animal_id=? AND t.state IN ('OPEN','CLAIMED','IN_PROGRESS','PENDING_ACCEPTANCE')
            ORDER BY t.id
            """).param(animalId).query(Long.class).list();
    }

    public TaskAnimalRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public List<Long> findAnimalIds(long taskId) {
        return jdbc.sql("SELECT animal_id FROM task_animal WHERE task_id = ? ORDER BY animal_id")
            .param(taskId).query(Long.class).list();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Link> lock(Link link) {
        return jdbc.sql("SELECT task_id, animal_id FROM task_animal WHERE task_id = ? AND animal_id = ? FOR UPDATE")
            .params(link.taskId(), link.animalId())
            .query((row, i) -> new Link(row.getLong("task_id"), row.getLong("animal_id"))).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Link> lockInOrder(Collection<Link> links) {
        return links.stream().distinct()
            .sorted(Comparator.comparingLong(Link::taskId).thenComparingLong(Link::animalId))
            .map(this::lock).flatMap(Optional::stream).toList();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(Link link) {
        jdbc.sql("INSERT INTO task_animal (task_id, animal_id) VALUES (?, ?)")
            .params(link.taskId(), link.animalId()).update();
    }
}
