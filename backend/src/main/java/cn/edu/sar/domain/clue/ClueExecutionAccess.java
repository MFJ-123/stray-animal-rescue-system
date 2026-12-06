package cn.edu.sar.domain.clue;

public interface ClueExecutionAccess {
    boolean mayReadForExecution(long actorId, long clueId);
}
