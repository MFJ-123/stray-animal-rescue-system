package cn.edu.sar.domain.rescue;

import cn.edu.sar.domain.rescue.RescuePartners.Actor;
import cn.edu.sar.domain.clue.TaskClues;
import cn.edu.sar.domain.rescue.RescuePartners.Change;
import cn.edu.sar.persistence.rescue.RescueStore;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static cn.edu.sar.domain.rescue.RescueProblem.*;
import static cn.edu.sar.persistence.rescue.RescueStore.*;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class TaskService {
    private final RescueStore s;
    private final RescuePartners p;
    private final TaskClues clues;
    public TaskService(RescueStore store,RescuePartners partners,TaskClues clues) { s=store; p=partners; this.clues=clues; }

    public Change create(Command c) {
        Actor a=p.currentActor();
        permit(a.rescueAdmin());
        return p.once(a.id(),"task/create",c.text("requestKey",1,100),c.body(),() -> {
            Long owner=c.optionalId("ownerId");
            if(owner!=null) p.lockActiveVolunteer(owner);
            long clueId=c.id("clueId");
            String species=clues.lockVerifiedMaster(clueId);
            require(s.openTasks(clueId).isEmpty(),"主线索已有未结任务");
            String state=owner==null?"OPEN":"CLAIMED";
            if(owner!=null) checkQuota(owner);
            String region=c.text("region",1,100);
            p.validateClassification(species,region);
            long id=s.insert("""
                insert into rescue_task(clue_id,region,instructions,priority,collaborator_limit,state,owner_id,created_at,open_since)
                values(?,?,?,?,?,?,?,?,?)
                """,clueId,region,c.text("instructions",1,500),c.choice("priority","NORMAL","HIGH"),
                    c.integer("collaboratorLimit",0,5),state,owner,s.now(),s.now());
            if(owner!=null) addParticipant(id,owner,"OWNER","ACTIVE");
            s.entry(id,a.id(),"CREATE","发布任务",true,null);
            p.record(a.id(),"TASK",id,"CREATE","",state,0,owner==null?List.of():List.of(owner));
            return Change.of(id,state,0);
        });
    }
    private void checkQuota(long owner) {
        require(s.count("select count(*) from rescue_task where owner_id=? and active_clue_id is not null",owner)<3,
                "负责人已有三项未结任务");
    }
    private long addParticipant(long task,long user,String kind,String state) {
        return s.insert("insert into participant(task_id,user_id,kind,state,created_at) values(?,?,?,?,?)",task,user,kind,state,s.now());
    }
    private long clueId(long taskId) {
        return number(s.one("select clue_id from rescue_task where id=?",taskId),"clue_id");
    }
    /** Called under the parent clue lock by withdrawal/merge, within the same transaction. */
    public void cancelUnclaimed(long taskId,String reason) {
        Actor actor=p.currentActor();
        var clue=s.clue(clueId(taskId));
        permit(actor.rescueAdmin() || matches(clue,"reporter_id",actor.id()));
        var task=s.task(taskId);
        require("OPEN".equals(task.get("state")),"须先协调已认领任务");
        var users=s.participants(taskId);
        s.endParticipants(taskId,reason);
        s.db.update("update rescue_task set state='CANCELLED',version=version+1 where id=?",taskId);
        s.entry(taskId,actor.id(),"CANCEL",reason,true,null);
        p.record(actor.id(),"TASK",taskId,"CANCEL","OPEN","CANCELLED",(int)number(task,"version")+1,users);
    }
    public Change act(long id,String action,Command c) {
        Actor a=p.currentActor();
        return p.once(a.id(),"task/"+id+"/"+action,c.text("requestKey",1,100),c.body(),() -> {
            boolean adminAction=Set.of("transfer","cancel","priority","acceptance").contains(action);
            if(adminAction) permit(a.rescueAdmin());
            else { permit(a.volunteer()); p.lockActiveVolunteer(a.id()); }
            Long target=action.equals("transfer")?c.optionalId("ownerId"):null;
            if(target!=null) p.lockActiveVolunteer(target);
            long clue=clueId(id);
            clues.lock(clue);
            var row=s.task(id);
            String state=row.get("state").toString(), next=state;
            boolean owner=matches(row,"owner_id",a.id());
            boolean collaborator=s.count("select count(*) from participant where task_id=? and user_id=? and kind='COLLABORATOR' and state='ACTIVE'",id,a.id())>0;
            if(!adminAction && !Set.of("claim","participants").contains(action))
                permit(owner || (action.equals("progress") && collaborator));
            s.checkVersion(row,c.version());
            require(!Set.of("COMPLETED","CANCELLED").contains(state),"任务已结束");
            var recipients=new LinkedHashSet<>(s.participants(id));
            String note="";
            Change response=null;
            switch(action) {
                case "claim" -> {
                    require(state.equals("OPEN"),"任务已被认领或取消");
                    checkQuota(a.id());
                    promote(id,a.id());
                    s.db.update("update rescue_task set owner_id=? where id=?",a.id(),id);
                    recipients.add(a.id());
                    next="CLAIMED";
                }
                case "participants" -> {
                    require(Set.of("CLAIMED","IN_PROGRESS").contains(state),"当前状态不能报名");
                    require(number(row,"collaborator_limit")>0 && !owner,"任务无协作名额或本人已是负责人");
                    require(s.count("select count(*) from participant where task_id=? and active_user=?",id,a.id())==0,"已有有效报名");
                    long registration=addParticipant(id,a.id(),"COLLABORATOR","PENDING");
                    response=Change.of(registration,"PENDING",0);
                    recipients.add(a.id());
                }
                case "start" -> {
                    require(state.equals("CLAIMED"),"只有已认领任务可以开始");
                    clues.markProcessing(clue,id,a.id());
                    next="IN_PROGRESS";
                }
                case "progress" -> {
                    if(owner && state.equals("CLAIMED")) { clues.markProcessing(clue,id,a.id()); next="IN_PROGRESS"; }
                    require(next.equals("IN_PROGRESS"),"当前阶段不能记录进度");
                    note=c.text("note",1,500);
                    Long replaces=c.optionalId("replacesId");
                    if(replaces!=null) require(s.count("select count(*) from task_entry where id=? and task_id=? and action='progress' and actor_id=?",
                            replaces,id,a.id())==1,"只能更正本人在此任务中的进度");
                    long entry=s.entry(id,a.id(),action,note,owner,replaces);
                    if(owner) publishSummary(entry,clue,c,recipients);
                    var photos=c.ids("attachmentIds",0,6);
                    if(!photos.isEmpty()) p.bindPhotos(a.id(),"TASK_ENTRY",entry,photos);
                }
                case "confirm-progress" -> {
                    require(state.equals("IN_PROGRESS"),"任务不在执行中");
                    require(s.db.update("update task_entry set confirmed=1 where id=? and task_id=? and action='progress' and confirmed=0",
                            c.id("entryId"),id)==1,"没有可确认的记录");
                    publishSummary(c.id("entryId"),clue,c,recipients);
                }
                case "owner-exit" -> {
                    require(Set.of("CLAIMED","IN_PROGRESS").contains(state),"当前状态不能申请退出");
                    note=c.text("reason",1,500);
                    recipients.addAll(p.rescueAdministrators());
                }
                case "transfer" -> {
                    require(Set.of("OPEN","CLAIMED","IN_PROGRESS").contains(state),"当前状态不能转派");
                    note=c.text("reason",1,500);
                    require(target!=null || !state.equals("OPEN"),"待认领任务须选择负责人");
                    if(target!=null) {
                        require(!matches(row,"owner_id",target),"新旧负责人相同");
                        checkQuota(target);
                    }
                    s.db.update("update participant set state='ENDED',reason=?,ended_at=?,version=version+1 where task_id=? and kind='OWNER' and state='ACTIVE'",note,s.now(),id);
                    if(target!=null) { promote(id,target); recipients.add(target); }
                    s.db.update("update rescue_task set owner_id=?,open_since=? where id=?",target,s.now(),id);
                    next=target==null?"OPEN":"CLAIMED";
                }
                case "result" -> {
                    require(state.equals("IN_PROGRESS"),"只有执行中任务可提交结果");
                    note=c.text("note",20,500);
                    String kind=c.choice("resultKind","RESCUED","NOT_FOUND","OTHER");
                    Long animal=c.optionalId("animalId");
                    String reason=c.text("noRecordReason",animal==null?1:0,500);
                    if(animal!=null) {
                        p.requireLinkableAnimal(a.id(),animal);
                        if(s.count("select count(*) from task_animal where task_id=? and animal_id=?",id,animal)==0)
                            s.db.update("insert into task_animal(task_id,animal_id) values(?,?)",id,animal);
                    }
                    long entry=s.entry(id,a.id(),"result",note,true,null);
                    s.db.update("update task_entry set result_kind=?,no_record_reason=? where id=?",kind,reason,entry);
                    recipients.addAll(p.rescueAdministrators());
                    next="PENDING_ACCEPTANCE";
                }
                case "acceptance" -> {
                    require(state.equals("PENDING_ACCEPTANCE"),"任务未提交验收");
                    next=c.choice("decision","COMPLETED","IN_PROGRESS");
                    note=c.text("reason",next.equals("IN_PROGRESS")?10:0,500);
                    if(next.equals("COMPLETED")) {
                        s.endParticipants(id,"验收完成");
                        s.db.update("update rescue_task set completed_at=? where id=?",s.now(),id);
                    }
                }
                case "cancel" -> {
                    note=c.text("reason",1,500);
                    next="CANCELLED";
                    s.endParticipants(id,note);
                }
                case "priority" -> s.db.update("update rescue_task set priority=? where id=?",c.choice("priority","NORMAL","HIGH"),id);
                default -> throw new RescueProblem(404,"未知任务操作");
            }
            if(!Set.of("progress","result").contains(action)) s.entry(id,a.id(),action,note,true,null);
            int version=c.version()+1;
            s.db.update("update rescue_task set state=?,version=?,updated_at=? where id=?",next,version,s.now(),id);
            p.record(a.id(),"TASK",id,action,state,next,version,List.copyOf(recipients));
            return response!=null?response:Change.of(id,next,version);
        });
    }
    private void publishSummary(long entry,long clue,Command c,Set<Long> recipients) {
        String summary=c.text("publicSummary",0,500);
        if(!summary.isBlank()) {
            s.db.update("update task_entry set public_note=? where id=?",summary,entry);
            recipients.addAll(clues.followers(clue));
        }
    }
    private void promote(long task,long user) {
        s.db.update("update participant set state='ENDED',reason='改任负责人',ended_at=?,version=version+1 where task_id=? and active_user=?",s.now(),task,user);
        addParticipant(task,user,"OWNER","ACTIVE");
    }
    public Change participation(long id,String action,Command c) {
        Actor a=p.currentActor();
        return p.once(a.id(),"participant/"+id+"/"+action,c.text("requestKey",1,100),c.body(),() -> {
            var identity=s.one("select user_id,task_id from participant where id=?",id);
            long taskId=number(identity,"task_id"), user=number(identity,"user_id");
            if(action.equals("confirm")) p.lockActiveVolunteer(user);
            var task=s.task(taskId);
            var r=s.one("select * from participant where id=? for update",id);
            boolean decision=action.equals("confirm") || action.equals("reject");
            permit(decision ? a.volunteer() && matches(task,"owner_id",a.id()) : user==a.id());
            s.checkVersion(r,c.version());
            require("COLLABORATOR".equals(r.get("kind")),"负责人须办理转派");
            require(!Set.of("CANCELLED","COMPLETED").contains(task.get("state")),"任务已结束");
            String from=r.get("state").toString();
            String next;
            String reason=c.text("reason",Set.of("reject","exit").contains(action)?1:0,500);
            if(action.equals("exit")) { require(from.equals("ACTIVE"),"只有已确认协作者可以退出"); next="EXITED"; }
            else {
                require(from.equals("PENDING"),"报名已被处理");
                next=switch(action) {
                    case "confirm" -> {
                        require(Set.of("CLAIMED","IN_PROGRESS").contains(task.get("state")),"当前阶段不能确认协作");
                        require(s.count("select count(*) from participant where task_id=? and kind='COLLABORATOR' and state='ACTIVE'",taskId)
                            < number(task,"collaborator_limit"),"协作者名额已满");
                        yield "ACTIVE";
                    }
                    case "reject" -> "CLOSED";
                    case "withdraw" -> "WITHDRAWN";
                    default -> throw new RescueProblem(404,"未知报名操作");
                };
            }
            s.db.update("update participant set state=?,reason=?,ended_at=?,version=version+1 where id=?",next,reason,next.equals("ACTIVE")?null:s.now(),id);
            s.entry(taskId,a.id(),"participant-"+action,reason,true,null);
            p.record(a.id(),"PARTICIPANT",id,action,from,next,c.version()+1,List.of(user));
            return Change.of(id,next,c.version()+1);
        });
    }
    public int remindUnclaimed() {
        var cutoff=Timestamp.from(s.clock.instant().minus(Duration.ofHours(24)));
        var ids=s.db.queryForList("select id from rescue_task where state='OPEN' and reminded_at is null and open_since<=? order by id limit 200",Long.class,cutoff);
        int sent=0;
        for(long id:ids) {
            if(s.db.update("update rescue_task set reminded_at=? where id=? and state='OPEN' and reminded_at is null and open_since<=?",s.now(),id,cutoff)==1) {
                p.remindAdministrators("rescue:unclaimed:"+id,id);
                sent++;
            }
        }
        return sent;
    }
}
