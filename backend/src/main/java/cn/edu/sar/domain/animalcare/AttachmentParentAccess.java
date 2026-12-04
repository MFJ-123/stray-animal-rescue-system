package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.security.CurrentAccess.Actor;

/** 附件所属业务对象的读取授权；C4 与 B/D/E 各自实现自己的对象范围。 */
public interface AttachmentParentAccess {
    boolean allows(Actor actor, String objectType, long objectId);
}
