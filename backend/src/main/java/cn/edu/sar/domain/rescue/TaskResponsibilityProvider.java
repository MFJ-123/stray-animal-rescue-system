package cn.edu.sar.domain.rescue;

import cn.edu.sar.domain.access.AccessModels.Responsibility;
import cn.edu.sar.domain.access.ResponsibilityProvider;
import cn.edu.sar.persistence.rescue.ParticipantRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

@Component
public class TaskResponsibilityProvider implements ResponsibilityProvider {
    private final RescueTaskRepository tasks;
    private final ParticipantRepository participants;

    public TaskResponsibilityProvider(RescueTaskRepository tasks, ParticipantRepository participants) {
        this.tasks = tasks;
        this.participants = participants;
    }

    @Override public String module() { return "TASK"; }

    @Override public List<Responsibility> findOpen(long userId) {
        return Stream.concat(
            tasks.findOwnedResponsibilities(userId).stream().map(id -> fact("TASK_OWNER", id, "负责的未结救助任务")),
            participants.findCollaborationResponsibilities(userId).stream().map(id -> fact("TASK_COLLABORATOR", id, "已确认的救助协作"))
        ).toList();
    }

    private Responsibility fact(String type, long task, String description) {
        return new Responsibility(type, Long.toString(task), description, "/api/v1/tasks/" + task);
    }
}
