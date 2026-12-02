package cn.edu.sar.domain.clue;

import cn.edu.sar.domain.rescue.Command;
import cn.edu.sar.domain.rescue.RescuePartners;
import cn.edu.sar.domain.rescue.RescuePartners.Actor;
import cn.edu.sar.domain.rescue.RescuePartners.Change;
import cn.edu.sar.domain.rescue.RescueProblem;
import cn.edu.sar.domain.rescue.TaskService;
import cn.edu.sar.persistence.rescue.RescueStore;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static cn.edu.sar.persistence.rescue.RescueStore.*;
import static cn.edu.sar.domain.rescue.RescueProblem.*;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class ClueService {
    private final RescueStore s;
    private final RescuePartners partners;
    private final TaskService tasks;
    public ClueService(RescueStore s, RescuePartners partners, TaskService tasks) {
        this.s=s; this.partners=partners; this.tasks=tasks;
    }
    public Change submit(Command c) {
        Actor actor=partners.currentActor();
        return partners.once(actor.id(),"clue/submit",c.text("requestKey",1,100),c.body(),() -> {
            String species=c.text("species",1,32), region=c.text("region",1,100);
            partners.validateClassification(species,region);
            String location=c.text("location",1,500), description=c.text("description",20,500);
            var found=c.time("foundAt");
            valid(!found.isAfter(s.clock.instant().plus(Duration.ofMinutes(5))),"发现时间晚于服务器时间五分钟");
            var photos=c.ids("attachmentIds",1,6);
            long id=s.insert("""
                insert into clue(reporter_id,species,region,detail_location,found_at,description,state,priority,created_at)
                values(?,?,?,?,?,?,'PENDING_REVIEW','NORMAL',?)
                """,actor.id(),species,region,location,Timestamp.from(found),description,s.now());
            partners.bindPhotos(actor.id(),"CLUE",id,photos);
            s.clueHistory(id,actor.id(),"SUBMITTED",description);
            partners.record(actor.id(),"CLUE",id,"SUBMITTED","","PENDING_REVIEW",0,partners.rescueAdministrators());
            return new Change(""+id,"PENDING_REVIEW",0);
        });
    }
    public Change act(long id,String action,Command c) {
        Actor a=partners.currentActor();
        return partners.once(a.id(),"clue/"+id+"/"+action,c.text("requestKey",1,100),c.body(),() -> {
            long target=action.equals("merge") ? c.id("targetId") : id;
            if (target < id) s.clue(target);
            var row=s.clue(id);
            var other=target==id ? row : s.clue(target);
            String state=(String)row.get("state");
            long reporter=number(row,"reporter_id");
            if (action.equals("follows") || action.equals("unfollow")) {
                if (action.equals("follows")) {
                    require(row.get("public_summary")!=null && Set.of("VERIFIED","PROCESSING","CLOSED").contains(state),"仅可关注公开线索");
                    if (s.count("select count(*) from clue_follow where clue_id=? and user_id=?",id,a.id())==0)
                        s.db.update("insert into clue_follow(clue_id,user_id) values(?,?)",id,a.id());
                } else s.db.update("delete from clue_follow where clue_id=? and user_id=?",id,a.id());
                return new Change(""+id,action.equals("follows")?"FOLLOWING":"UNFOLLOWED",(int)number(row,"version"));
            }
            if (Set.of("supplements","withdraw").contains(action)) permit(a.id()==reporter);
            else permit(a.rescueAdmin());
            s.checkVersion(row,c.version());
            String next=state;
            String note="";
            String event=action;
            switch(action) {
                case "review" -> {
                    require(state.equals("PENDING_REVIEW"),"只有待审核线索允许审核");
                    next=c.choice("decision","VERIFIED","NEEDS_INFO","REJECTED");
                    note=c.text("reason",next.equals("VERIFIED")?0:10,500);
                    String summary=c.text("publicSummary",0,500);
                    String priority=c.body().has("priority")?c.choice("priority","NORMAL","HIGH"):"NORMAL";
                    boolean publish=next.equals("VERIFIED") && !summary.isBlank();
                    s.db.update("update clue set public_summary=?,priority=?,published_at=? where id=?",
                            publish?summary:null,priority,publish?s.now():null,id);
                }
                case "supplements" -> {
                    require(Set.of("PENDING_REVIEW","NEEDS_INFO","VERIFIED","PROCESSING").contains(state),"当前线索不能补充");
                    note=c.text("description",20,500);
                    if (state.equals("PENDING_REVIEW") || state.equals("NEEDS_INFO")) {
                        next="PENDING_REVIEW";
                        String region=c.body().has("region")?c.text("region",1,100):row.get("region").toString();
                        String species=c.body().has("species")?c.text("species",1,32):row.get("species").toString();
                        String location=c.body().has("location")?c.text("location",1,500):row.get("detail_location").toString();
                        var found=c.body().has("foundAt")?Timestamp.from(c.time("foundAt")):row.get("found_at");
                        if(c.body().has("foundAt")) valid(!c.time("foundAt").isAfter(s.clock.instant().plusSeconds(300)),"发现时间无效");
                        partners.validateClassification(species,region);
                        s.db.update("update clue set region=?,species=?,detail_location=?,found_at=?,description=? where id=?",
                                region,species,location,found,note,id);
                    }
                }
                case "withdraw","merge","close","reopen" -> {
                    note=c.text("reason",1,500);
                    var open=s.openTasks(id);
                    if(action.equals("withdraw")) {
                        require(Set.of("PENDING_REVIEW","NEEDS_INFO","VERIFIED","PROCESSING").contains(state),"终态线索不能撤回");
                        if(state.equals("PROCESSING") || open.stream().anyMatch(t -> !s.task(t).get("state").equals("OPEN"))) event="TERMINATION_REQUESTED";
                        else {
                            for(long t:open) tasks.cancelUnclaimed(t,note);
                            next="WITHDRAWN";
                        }
                    } else if(action.equals("merge")) {
                        require(id!=target && Set.of("PENDING_REVIEW","VERIFIED","NEEDS_INFO","PROCESSING").contains(state)
                                && Set.of("VERIFIED","PROCESSING").contains(other.get("state")) && other.get("master_id")==null,
                                "请选择另一条有效主线索");
                        require(s.count("select count(*) from clue where master_id=?",id)==0,"已有从属线索，请先协调合并关系");
                        var blocked=new ArrayList<Long>();
                        for(long t:open) if(!s.task(t).get("state").equals("OPEN")) blocked.add(t);
                        for(long t:s.openTasks(target)) if(!s.task(t).get("state").equals("OPEN")) blocked.add(t);
                        require(blocked.isEmpty(),"请先协调已认领任务 "+blocked);
                        for(long t:open) tasks.cancelUnclaimed(t,note);
                        s.db.update("update clue set master_id=? where id=?",target,id);
                        next="MERGED";
                    } else if(action.equals("close")) {
                        require(Set.of("VERIFIED","PROCESSING").contains(state) && open.isEmpty(),"状态不支持关闭或存在未结任务 "+open);
                        s.db.update("update clue set outcome=? where id=?",c.choice("outcome","RESCUED","NOT_FOUND","OTHER"),id);
                        next="CLOSED";
                    } else {
                        require(state.equals("PROCESSING") && open.isEmpty() &&
                                s.count("select count(*) from rescue_task where clue_id=? and state='CANCELLED'",id)>0,"须先取消相关任务");
                        next="VERIFIED";
                    }
                }
                default -> throw new RescueProblem(404,"未知线索操作");
            }
            s.db.update("update clue set state=?,version=version+1,updated_at=? where id=?",next,s.now(),id);
            long history=s.insert("insert into clue_history(clue_id,actor_id,action,note,created_at) values(?,?,?,?,?)",id,a.id(),event,note,s.now());
            if(action.equals("supplements")) {
                var photos=c.ids("attachmentIds",0,6);
                if(!photos.isEmpty()) partners.bindPhotos(a.id(),"CLUE_HISTORY",history,photos);
            }
            var recipients=new LinkedHashSet<Long>(); recipients.add(reporter);
            if(event.equals("TERMINATION_REQUESTED") || next.equals("PENDING_REVIEW")) recipients.addAll(partners.rescueAdministrators());
            if(row.get("public_summary")!=null && action.equals("close"))
                recipients.addAll(s.db.queryForList("select user_id from clue_follow where clue_id=?",Long.class,id));
            int version=c.version()+1;
            partners.record(a.id(),"CLUE",id,event,state,next,version,List.copyOf(recipients));
            return new Change(""+id,next,version);
        });
    }
}
