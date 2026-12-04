package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.security.CurrentAccess.Actor;

/** Scope for attachments bound to history outside C4. */
public interface AttachmentParentAccess {
    boolean allows(Actor actor, String objectType, long objectId);
}
