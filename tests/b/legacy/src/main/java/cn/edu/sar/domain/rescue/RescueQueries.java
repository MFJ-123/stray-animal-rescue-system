package cn.edu.sar.domain.rescue;

import cn.edu.sar.persistence.rescue.RescueStore;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.sar.domain.rescue.RescueProblem.*;
import static cn.edu.sar.persistence.rescue.RescueStore.*;

@Service
@Transactional(readOnly=true)
public class RescueQueries {
    private final RescueStore s;
    private final RescuePartners p;
    public RescueQueries(RescueStore s,RescuePartners p) { this.s=s; this.p=p; }
    private static final String PUBLIC="public_summary is not null and state in ('VERIFIED','PROCESSING','CLOSED')";
    private static final String CLUE_FIELDS="id,species,region,state,version,public_summary,priority,created_at";
    private static final String TASK_FIELDS="id,clue_id,region,priority,state,version,collaborator_limit,created_at";
    public record Page(List<Map<String,Object>> items,int total,int page,int pageSize) {}
    public Page list(String scope,String species,String region,String status,String keyword,String sort,int page,int size) {
        valid(page>=1 && size>=1 && size<=50 && keyword.length()<=100,"分页或关键词无效");
        valid(Set.of("latest","priority","updated").contains(sort),"排序无效");
        String table,fields,where;
        var args=new ArrayList<Object>();
        switch(scope) {
            case "public" -> { table="clue"; fields=CLUE_FIELDS; where=PUBLIC; }
            case "mine","review" -> {
                var a=p.currentActor();
                table="clue"; fields=CLUE_FIELDS;
                if(scope.equals("review")) { permit(a.rescueAdmin()); where="1=1"; }
                else { where="reporter_id=?"; args.add(a.id()); }
            }
            case "tasks" -> {
                var a=p.currentActor(); permit(a.volunteer() || a.rescueAdmin());
                table="rescue_task"; fields=TASK_FIELDS; where="1=1";
            }
            default -> throw new RescueProblem(404,"未知列表");
        }
        if(!region.isBlank()) { where+=" and region=?"; args.add(region); }
        if(!status.isBlank()) { where+=" and state=?"; args.add(status); }
        if(!species.isBlank() && table.equals("clue")) { where+=" and species=?"; args.add(species); }
        if(!keyword.isBlank()) {
            String column=scope.equals("public")?"public_summary":table.equals("clue")?"description":"region";
            where+=" and locate(?, "+column+")>0"; args.add(keyword);
        }
        String from=" from "+table+" where "+where;
        int total=s.count("select count(*)"+from,args.toArray());
        args.add(size); args.add((long)(page-1)*size);
        String order=switch(sort) {
            case "priority" -> "case when priority='HIGH' then 0 else 1 end,id desc";
            case "updated" -> "updated_at desc,id desc";
            default -> scope.equals("public")?"published_at desc,id desc":"created_at desc,id desc";
        };
        return new Page(rows("select "+fields+from+" order by "+order+" limit ? offset ?",args.toArray()),total,page,size);
    }
    private List<Map<String,Object>> rows(String sql,Object... args) {
        return s.db.queryForList(sql,args).stream().map(this::wire).toList();
    }
    private Map<String,Object> wire(Map<String,Object> row) {
        Map<String,Object> result=new LinkedHashMap<>();
        row.forEach((rawKey,value) -> {
            String key=rawKey.toLowerCase(Locale.ROOT);
            if(value!=null && (key.equals("id") || key.endsWith("_id"))) value=value.toString();
            if(value instanceof java.time.LocalDateTime time) value=time.toInstant(java.time.ZoneOffset.UTC).toString();
            if(value instanceof Timestamp time) value=time.toInstant().toString();
            result.put(key,value);
        });
        return result;
    }
    public Map<String,Object> publicClue(long id) {
        var result=wire(s.one("select "+CLUE_FIELDS+" from clue where id=? and "+PUBLIC,id));
        result.put("history",rows("""
            select e.id,e.action,e.public_note as note,e.created_at from task_entry e
            join rescue_task t on t.id=e.task_id where t.clue_id=? and e.confirmed=1 and e.public_note is not null order by e.id
            """,id));
        return result;
    }
    public Map<String,Object> clueDetail(long id) {
        var a=p.currentActor();
        var row=s.one("select "+CLUE_FIELDS+",reporter_id,master_id,detail_location,description,found_at,outcome from clue where id=?",id);
        boolean internal=a.rescueAdmin() || matches(row,"reporter_id",a.id());
        boolean assigned=a.volunteer() && s.count("""
            select count(*) from rescue_task t join participant r on t.id=r.task_id
            where t.clue_id=? and t.active_clue_id is not null and r.user_id=? and r.state='ACTIVE'
            """,id,a.id())>0;
        permit(internal || assigned);
        var result=wire(row);
        if(!internal) result.remove("reporter_id");
        result.put("attachmentIds",p.photoIds(a.id(),"CLUE",id));
        if(internal) {
            var history=rows("select id,action,note,created_at from clue_history where clue_id=? order by id",id);
            for(var item:history) if("supplements".equals(item.get("action")))
                item.put("attachmentIds",p.photoIds(a.id(),"CLUE_HISTORY",Long.parseLong(item.get("id").toString())));
            result.put("history",history);
        }
        return result;
    }
    public List<Map<String,Object>> candidates(long id) {
        permit(p.currentActor().rescueAdmin());
        var clue=s.one("select region,found_at from clue where id=?",id);
        var found=s.db.queryForObject("select found_at from clue where id=?",Timestamp.class,id).toInstant();
        return rows("select "+CLUE_FIELDS+" from clue where id<>? and master_id is null and state in ('VERIFIED','PROCESSING') and region=? and found_at between ? and ? order by found_at,id limit 50",
            id,clue.get("region"),Timestamp.from(found.minus(Duration.ofHours(24))),Timestamp.from(found.plus(Duration.ofHours(24))));
    }
    public Map<String,Object> taskDetail(long id) {
        var a=p.currentActor();
        permit(a.volunteer() || a.rescueAdmin());
        var row=wire(s.one("select "+TASK_FIELDS+",owner_id from rescue_task where id=?",id));
        boolean owner=Long.toString(a.id()).equals(row.get("owner_id")) && a.volunteer()
                && !Set.of("COMPLETED","CANCELLED").contains(row.get("state"));
        boolean manager=a.rescueAdmin() || owner;
        boolean member=s.count("select count(*) from participant where task_id=? and user_id=? and state='ACTIVE'",id,a.id())>0;
        if(manager || member) {
            row.put("instructions",s.one("select instructions from rescue_task where id=?",id).get("instructions"));
            row.put("detail_location",s.one("select detail_location from clue where id=?",row.get("clue_id")).get("detail_location"));
        }
        String query="select id,user_id,kind,state,reason,version from participant where task_id=?";
        row.put("participants", manager?rows(query+" order by id",id):rows(query+" and user_id=? order by id",id,a.id()));
        if(manager || member) {
            String entries="select id,actor_id,action,note,confirmed,replaces_id,result_kind,no_record_reason,created_at from task_entry where task_id=?";
            var history=manager?rows(entries+" order by id",id):rows(entries+" and action='progress' and (confirmed=1 or actor_id=?) order by id",id,a.id());
            for(var item:history) if("progress".equals(item.get("action")))
                item.put("attachmentIds",p.photoIds(a.id(),"TASK_ENTRY",Long.parseLong(item.get("id").toString())));
            row.put("history",history);
        }
        return row;
    }
    // Internal service calls for A (qualification suspension) and C (animal archive).
    public List<Map<String,Object>> openResponsibilities(long user) {
        return rows("select t.id,r.kind,r.state from rescue_task t join participant r on r.task_id=t.id where r.user_id=? and r.state in ('PENDING','ACTIVE') and t.active_clue_id is not null",user);
    }
    public List<Map<String,Object>> openTasksForAnimal(long animal) {
        return rows("select t.id,t.state,t.owner_id from task_animal a join rescue_task t on t.id=a.task_id where a.animal_id=? and t.active_clue_id is not null",animal);
    }
    public List<Map<String,Object>> openTasksForClue(long clue) {
        return rows("select id,state,owner_id from rescue_task where active_clue_id=?",clue);
    }
    /** E authorizes the report and converts the chosen Shanghai dates to a half-open UTC interval. */
    public record Workload(int cluesSubmitted,int tasksAccepted) {}
    public Workload workload(java.time.Instant fromInclusive,java.time.Instant toExclusive) {
        valid(fromInclusive.isBefore(toExclusive),"统计起止日期无效");
        var from=Timestamp.from(fromInclusive);
        var to=Timestamp.from(toExclusive);
        return new Workload(s.count("select count(*) from clue where created_at>=? and created_at<?",from,to),
                s.count("select count(*) from rescue_task where completed_at>=? and completed_at<?",from,to));
    }
}
