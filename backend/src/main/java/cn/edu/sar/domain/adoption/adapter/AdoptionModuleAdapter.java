package cn.edu.sar.domain.adoption.adapter;

import cn.edu.sar.domain.adoption.AdoptionModels.ApplicationRow;
import cn.edu.sar.domain.adoption.AdoptionModels.ReservationRow;
import cn.edu.sar.domain.animalcare.AnimalModels.Blocker;
import cn.edu.sar.domain.animalcare.AnimalCarePorts.AdoptionModulePort;
import cn.edu.sar.domain.followup.AdoptionFacts.EndedByDeath;
import cn.edu.sar.persistence.adoption.AdoptionRepository;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * C 调用领养模块的入口：归档/死亡/暂停发布时检查并清理未结领养事项。
 * 由 C 的外层事务调用，本类使用 REQUIRED 加入同一事务。
 */
@Component
public class AdoptionModuleAdapter implements AdoptionModulePort {

    private final AdoptionRepository repo;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public AdoptionModuleAdapter(AdoptionRepository repo, Clock clock, ApplicationEventPublisher events) {
        this.repo = repo;
        this.clock = clock;
        this.events = events;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public List<Blocker> openBlockers(long animalId) {
        List<Blocker> blockers = new ArrayList<>();
        Long pending = repo.jdbc().queryForObject(
            "SELECT COUNT(*) FROM adoption_application WHERE animal_id=? AND state IN ('SUBMITTED','UNDER_REVIEW','RESERVED')",
            Long.class, animalId);
        if (pending != null && pending > 0) {
            blockers.add(new Blocker("ADOPTION", Long.toString(animalId), "仍有 " + pending + " 条未结领养申请"));
        }
        ReservationRow reservation = repo.activeReservation(animalId);
        if (reservation != null) {
            blockers.add(new Blocker("ADOPTION", Long.toString(reservation.id()), "存在有效预留"));
        }
        return blockers;
    }

    @Override
    @Transactional
    public void releaseReservation(long animalId, String reason) {
        ReservationRow reservation = repo.activeReservation(animalId);
        if (reservation == null) return;
        repo.releaseReservation(reservation.id(), "ADMIN_RELEASED", clock.instant());
        repo.cancelHandover(reservation.id());
        ApplicationRow application = repo.application(reservation.applicationId(), true);
        if (application != null && "RESERVED".equals(application.state())) {
            repo.updateApplication(application.id(), "TERMINATED", null, "RELEASED_BY_CARE", null,
                application.conditionVersion(), application.version(), clock.instant());
        }
    }

    @Override
    @Transactional
    public void endAdoptionOnDeath(long animalId, String basis) {
        var ids = repo.jdbc().queryForList(
            "SELECT id FROM adoption WHERE animal_id=? AND adoption_key='ACTIVE' FOR UPDATE", Long.class, animalId);
        if (ids.isEmpty()) return;
        long adoptionId = ids.get(0);
        repo.jdbc().update(
            "UPDATE adoption SET adoption_key=NULL, ended_at=?, end_reason='DECEASED', version=version+1 "
                + "WHERE id=?", cn.edu.sar.persistence.access.AccessRepository.at(clock.instant()), adoptionId);
        repo.jdbc().update(
            "UPDATE adoption_application SET state='TERMINATED', decision_note=?, version=version+1, updated_at=? "
                + "WHERE animal_id=? AND state IN ('SUBMITTED','UNDER_REVIEW','RESERVED')",
            basis, cn.edu.sar.persistence.access.AccessRepository.at(clock.instant()), animalId);
        events.publishEvent(new EndedByDeath(adoptionId));
    }
}
