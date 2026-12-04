package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.domain.b.CRescuePort;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import cn.edu.sar.persistence.animalcare.AttachmentRepository;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** C-side implementation of B's animal and attachment contract. */
@Component
public class RescueCareAdapter implements CRescuePort {
    private static final Set<String> RESCUE_ATTACHMENTS = Set.of("CLUE_REVIEW", "TASK_PROGRESS");
    private final AnimalRepository animals;
    private final AttachmentRepository attachments;
    private final AttachmentService files;
    private final ObjectAuthorization objects;

    public RescueCareAdapter(AnimalRepository animals, AttachmentRepository attachments,
                             AttachmentService files, ObjectAuthorization objects) {
        this.animals = animals;
        this.attachments = attachments;
        this.files = files;
        this.objects = objects;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireAnimalType(long actorId, long typeId) {
        if (animals.type(typeId) == null) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ANIMAL_TYPE", "请选择有效的动物类别");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void bindAttachments(long actorId, String objectType, long objectId, List<Long> attachmentIds) {
        if (!RESCUE_ATTACHMENTS.contains(objectType)) throw new IllegalArgumentException("Invalid rescue attachment parent");
        files.bind(actorId, attachmentIds.stream().distinct().sorted().toList(), objectType, objectId);
    }

    @Override
    public Download authorizeDownload(long actorId, String objectType, long objectId, long attachmentId) {
        var attachment = attachments.find(attachmentId, false);
        if (!RESCUE_ATTACHMENTS.contains(objectType) || attachment == null || !objectType.equals(attachment.objectType())
                || !Long.toString(objectId).equals(attachment.objectId())) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "ATTACHMENT_NOT_FOUND", "该记录没有此附件");
        }
        var id = Long.toString(attachmentId);
        objects.require(actorId, "ATTACHMENT", id, "READ");
        return new Download(id, "/api/v1/attachments/" + id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void checkAnimal(long actorId, long animalId) {
        var animal = animals.find(animalId, true);
        if (animal == null) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "ANIMAL_NOT_FOUND", "动物档案不存在");
        }
        objects.require(actorId, "ANIMAL", Long.toString(animalId), "READ");
        if (animal.deathConfirmed()) {
            throw new BusinessException(HttpStatus.CONFLICT, "ANIMAL_DEATH_CONFIRMED", "已确认死亡的动物不能新增救助关联");
        }
        if ("ARCHIVED".equals(animal.state()) || animal.deathPending()) {
            throw new BusinessException(HttpStatus.CONFLICT, "ANIMAL_STATE_INVALID", "动物档案当前状态不允许关联");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void checkPendingCareTransfer(long actorId, long animalId) {
        if (animals.hasLockedPendingTransfer(animalId)) {
            throw new BusinessException(HttpStatus.CONFLICT, "CARE_TRANSFER_PENDING", "请先处理动物的待确认照护交接");
        }
    }
}
