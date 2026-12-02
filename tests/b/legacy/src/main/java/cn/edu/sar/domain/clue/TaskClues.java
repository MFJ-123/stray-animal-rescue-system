package cn.edu.sar.domain.clue;

import cn.edu.sar.domain.rescue.RescuePartners;
import cn.edu.sar.persistence.rescue.RescueStore;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static cn.edu.sar.domain.rescue.RescueProblem.require;
import static cn.edu.sar.persistence.rescue.RescueStore.number;

/** C2 operations invoked from C3's outer transaction. Lock the clue before its tasks. */
@Service
@Transactional(propagation=Propagation.MANDATORY)
public class TaskClues {
    private final RescueStore store;
    private final RescuePartners partners;
    public TaskClues(RescueStore store, RescuePartners partners) { this.store=store; this.partners=partners; }
    public String lockVerifiedMaster(long id) {
        var clue=store.clue(id);
        require("VERIFIED".equals(clue.get("state")) && clue.get("master_id")==null,"只能从已核实主线索发起任务");
        return clue.get("species").toString();
    }
    public void lock(long id) { store.clue(id); }
    public List<Long> followers(long id) {
        return store.db.queryForList("""
            select f.user_id from clue_follow f join clue c on c.id=f.clue_id
            where f.clue_id=? and c.public_summary is not null and c.state in ('VERIFIED','PROCESSING','CLOSED')
            """,Long.class,id);
    }
    public void markProcessing(long clueId,long taskId,long actor) {
        var clue=store.clue(clueId);
        require(store.count("select count(*) from rescue_task where id=? and active_clue_id=?",taskId,clueId)==1,"任务与主线索不匹配");
        if("PROCESSING".equals(clue.get("state"))) return;
        require("VERIFIED".equals(clue.get("state")),"主线索已不适合开始执行");
        store.db.update("update clue set state='PROCESSING',version=version+1,updated_at=? where id=?",store.now(),clueId);
        store.clueHistory(clueId,actor,"START","关联救助任务开始执行");
        var recipients=new LinkedHashSet<Long>(followers(clueId));
        recipients.add(number(clue,"reporter_id"));
        partners.record(actor,"CLUE",clueId,"START","VERIFIED","PROCESSING",(int)number(clue,"version")+1,List.copyOf(recipients));
    }
}
