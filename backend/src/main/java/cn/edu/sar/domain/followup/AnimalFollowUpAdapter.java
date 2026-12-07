package cn.edu.sar.domain.followup;

import cn.edu.sar.domain.animalcare.AnimalCarePorts.FollowUpModulePort;
import cn.edu.sar.domain.animalcare.AnimalModels.Blocker;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class AnimalFollowUpAdapter implements FollowUpModulePort {
    private final FollowUpRepository repo;

    public AnimalFollowUpAdapter(FollowUpRepository repo) { this.repo = repo; }

    @Override public boolean available() { return true; }

    @Override
    public List<Blocker> openBlockers(long animalId) {
        var blockers = new ArrayList<Blocker>();
        repo.openVisitIdsForAnimal(animalId).forEach(id -> blockers.add(new Blocker("VISIT", id.toString(), "回访未结")));
        repo.openReturnIdsForAnimal(animalId).forEach(id -> blockers.add(new Blocker("RETURN", id.toString(), "退养尚未接回")));
        return blockers;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void closeFollowUp(AdoptionFacts.EndedByDeath event) {
        repo.cancelOpenFollowUpForDeath(event.adoptionId());
    }
}
