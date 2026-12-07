package cn.edu.sar.domain.rescue;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.animalcare.AnimalCarePorts.TaskModulePort;
import cn.edu.sar.domain.animalcare.AnimalModels.Blocker;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import cn.edu.sar.persistence.rescue.TaskAnimalRepository;
import cn.edu.sar.persistence.rescue.TaskAnimalRepository.Link;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class AnimalTaskAdapter implements TaskModulePort {
    private final RescueTaskRepository tasks;
    private final TaskAnimalRepository links;

    public AnimalTaskAdapter(RescueTaskRepository tasks, TaskAnimalRepository links) {
        this.tasks = tasks;
        this.links = links;
    }

    @Override public boolean available() { return true; }

    @Override
    public void link(long taskId, long animalId) {
        if (tasks.find(taskId).isEmpty())
            throw new BusinessException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND", "救助任务不存在");
        if (!links.findAnimalIds(taskId).contains(animalId)) links.insert(new Link(taskId, animalId));
    }

    @Override
    public List<Blocker> openBlockers(long animalId) {
        return links.openTaskIds(animalId).stream()
            .map(id -> new Blocker("RESCUE", id.toString(), "救助任务尚未结案")).toList();
    }
}
