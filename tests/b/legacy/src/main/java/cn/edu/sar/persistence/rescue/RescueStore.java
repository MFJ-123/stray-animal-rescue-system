package cn.edu.sar.persistence.rescue;

import cn.edu.sar.domain.rescue.RescueProblem;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class RescueStore {
    public final JdbcTemplate db;
    public final Clock clock;
    public RescueStore(JdbcTemplate db, Clock clock) { this.db = db; this.clock = clock; }
    public Timestamp now() { return Timestamp.from(clock.instant()); }
    public Map<String,Object> one(String sql, Object... args) {
        var rows = db.queryForList(sql,args);
        if (rows.isEmpty()) throw new RescueProblem(404,"记录不存在或不可见");
        return rows.get(0);
    }
    public int count(String sql, Object... args) { return Objects.requireNonNull(db.queryForObject(sql,Integer.class,args)); }
    public long insert(String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        db.update(connection -> {
            var statement = connection.prepareStatement(sql,new String[]{"id"});
            for (int i=0;i<args.length;i++) statement.setObject(i+1,args[i]);
            return statement;
        },keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }
    public static long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    public static boolean matches(Map<String,Object> row,String key,long n) { return row.get(key)!=null && number(row,key)==n; }
    public Map<String,Object> clue(long id) { return one("select * from clue where id=? for update",id); }
    public Map<String,Object> task(long id) { return one("select * from rescue_task where id=? for update",id); }
    public List<Long> openTasks(long clueId) {
        return db.queryForList("select id from rescue_task where active_clue_id=? order by id for update",Long.class,clueId);
    }
    public void checkVersion(Map<String,Object> row, int version) {
        RescueProblem.require(matches(row,"version",version),"记录已更新，当前版本 " + row.get("version") + "，请刷新");
    }
    public void clueHistory(long clue,long actor,String action,String note) {
        db.update("insert into clue_history(clue_id,actor_id,action,note,created_at) values(?,?,?,?,?)",clue,actor,action,note,now());
    }
    public long entry(long task,long actor,String action,String note,boolean confirmed,Long replaces) {
        return insert("insert into task_entry(task_id,actor_id,action,note,confirmed,replaces_id,created_at) values(?,?,?,?,?,?,?)",
                task,actor,action,note,confirmed?1:0,replaces,now());
    }
    public List<Long> participants(long task) {
        return db.queryForList("select user_id from participant where task_id=? and state in ('PENDING','ACTIVE') order by user_id",Long.class,task);
    }
    public void endParticipants(long task,String reason) {
        db.update("update participant set state=case when state='ACTIVE' then 'ENDED' else 'CLOSED' end,version=version+1,reason=?,ended_at=? where task_id=? and state in ('PENDING','ACTIVE')",reason,now(),task);
    }
}
