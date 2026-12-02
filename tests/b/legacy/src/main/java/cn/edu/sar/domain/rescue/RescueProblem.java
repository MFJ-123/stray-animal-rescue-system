package cn.edu.sar.domain.rescue;

public class RescueProblem extends RuntimeException {
    public final int status;
    public RescueProblem(int status, String message) { super(message); this.status = status; }
    public static void valid(boolean condition, String message) { if (!condition) throw new RescueProblem(400, message); }
    public static void permit(boolean condition) { if (!condition) throw new RescueProblem(403, "当前身份无权执行此操作"); }
    public static void require(boolean condition, String message) { if (!condition) throw new RescueProblem(409, message); }
}
