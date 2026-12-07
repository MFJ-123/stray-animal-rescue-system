package cn.edu.sar.domain.followup;

/** C 的动物与照护模块登记到本进程的能力：接回时安排新照护人并把动物转为照护中。 */
public interface AnimalCareFacts {
    void resumeCareAfterReturn(long actor, long animalId, long keeperId, long returnId);
}
