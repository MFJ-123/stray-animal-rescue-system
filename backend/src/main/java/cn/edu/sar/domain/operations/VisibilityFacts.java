package cn.edu.sar.domain.operations;

/** 公开可见性联动：举报处置为隐藏时由内容所属模块实现（任务、线索等）。 */
public interface VisibilityFacts {
    boolean isPublic(String objectType, long objectId);

    /** @return true 表示该类型由本模块负责 */
    boolean hide(String objectType, long objectId, long sourceId, String reason);
}
