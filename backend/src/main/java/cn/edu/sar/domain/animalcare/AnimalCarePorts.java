package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.animalcare.AnimalModels.Blocker;
import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * C4 依赖的其他业务包端口。默认实现一律失败关闭：模块未接入时拒绝承诺成功，
 * 由各模块负责人提供真实实现（Spring 中唯一的 Bean）后自动启用。
 */
public final class AnimalCarePorts {
    private AnimalCarePorts() {}

    public interface TaskModulePort {
        boolean available();
        void link(long taskId, long animalId);
        List<Blocker> openBlockers(long animalId);
    }

    public interface AdoptionModulePort {
        boolean available();
        List<Blocker> openBlockers(long animalId);
        void releaseReservation(long animalId, String reason);
        void endAdoptionOnDeath(long animalId, String basis);
    }

    public interface FollowUpModulePort {
        boolean available();
        List<Blocker> openBlockers(long animalId);
    }

    public static TaskModulePort unavailableTasks() {
        return new TaskModulePort() {
            public boolean available() { return false; }
            public void link(long taskId, long animalId) { throw unavailable("救助任务"); }
            public List<Blocker> openBlockers(long animalId) { return List.of(); }
        };
    }
    public static AdoptionModulePort unavailableAdoption() {
        return new AdoptionModulePort() {
            public boolean available() { return false; }
            public List<Blocker> openBlockers(long animalId) { return List.of(); }
            public void releaseReservation(long animalId, String reason) { throw unavailable("领养申请"); }
            public void endAdoptionOnDeath(long animalId, String basis) { throw unavailable("领养申请"); }
        };
    }
    public static FollowUpModulePort unavailableFollowUp() {
        return new FollowUpModulePort() {
            public boolean available() { return false; }
            public List<Blocker> openBlockers(long animalId) { return List.of(); }
        };
    }
    private static BusinessException unavailable(String module) {
        return new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "MODULE_UNAVAILABLE", module + "模块尚未接入，不能确认该步骤");
    }
}
