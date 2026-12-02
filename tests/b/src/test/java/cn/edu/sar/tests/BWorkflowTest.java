package cn.edu.sar.tests;

import cn.edu.sar.domain.clue.ClueService;
import cn.edu.sar.domain.rescue.*;
import cn.edu.sar.persistence.rescue.RescueStore;
import cn.edu.sar.web.rescue.RescueController;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntPredicate;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BWorkflowTest {
    static final ObjectMapper JSON=new ObjectMapper();
    static final Instant NOW=Instant.parse("2026-11-08T02:00:00Z");
    static final String description="校内发现一只需要救助的流浪动物，已留在附近等待救助人员确认。";
    static final ThreadLocal<RescuePartners.Actor> actor=new ThreadLocal<>();
    AnnotationConfigApplicationContext ctx;
    JdbcTemplate db;
    ClueService clues;
    TaskService tasks;
    RescueQueries reads;
    int base;
    static final AtomicInteger sequence=new AtomicInteger(1000);

    @Configuration @EnableTransactionManagement(proxyTargetClass=true)
    @Import({ClueService.class,cn.edu.sar.domain.clue.TaskClues.class,TaskService.class,RescueQueries.class,RescueStore.class,RescueController.class})
    static class Config {
        @Bean DataSource dataSource() {
            String url=System.getenv("B_TEST_JDBC_URL");
            return url==null ? new DriverManagerDataSource("jdbc:h2:mem:b"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=30000","sa","")
                    :new DriverManagerDataSource(url,System.getenv("B_TEST_DB_USER"),System.getenv("B_TEST_DB_PASSWORD"));
        }
        @Bean Clock clock() { return Clock.fixed(NOW,ZoneOffset.UTC); }
        @Bean JdbcTemplate jdbc(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean DataSourceTransactionManager tx(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean RescuePartners partners(JdbcTemplate jdbc) {return new Fixtures(jdbc);}
    }
    // Test-only implementations of A and C. Idempotency, outbox and attachment references use the same DB transaction.
    static class Fixtures implements RescuePartners {
        final JdbcTemplate db;
        Fixtures(JdbcTemplate db) {this.db=db;}
        public Actor currentActor() { return Objects.requireNonNull(actor.get()); }
        public List<Long> rescueAdministrators() {return List.of(1000L);}
        public String requestId() {return "b-integration";}
        public void lockActiveVolunteer(long user) {
            int active=db.queryForObject("select active from account where id=? for update",Integer.class,user);
            RescueProblem.permit(active==1);
        }
        public void validateClassification(String species,String region) { RescueProblem.valid(species.equals("DOG") && region.equals("东区"),"无效分类"); }
        public void bindPhotos(long actor,String type,long id,List<Long> ids) {
            for(long photo:ids) {
                RescueProblem.permit(photo==actor);
                db.update("insert into test_photo(actor_id,object_type,object_id,photo_id) values(?,?,?,?)",actor,type,id,photo);
            }
        }
        public List<String> photoIds(long actor,String type,long id) {
            return db.queryForList("select photo_id from test_photo where object_type=? and object_id=?",String.class,type,id);
        }
        public void requireLinkableAnimal(long actor,long animal) { RescueProblem.require(animal==77,"动物不可关联"); }
        public Change once(long actor,String op,String key,JsonNode body,Supplier<Change> work) {
            db.update("insert into test_request(actor_id,rkey,op,payload) values(?,?,?,?) on duplicate key update rkey=rkey",actor,key,op,body.toString());
            var r=db.queryForMap("select * from test_request where actor_id=? and rkey=? for update",actor,key);
            RescueProblem.require(op.equals(r.get("op")) && body.toString().equals(r.get("payload")),"请求标识冲突");
            if(r.get("object_id")!=null) return new Change(r.get("object_id").toString(),r.get("state").toString(),((Number)r.get("ver")).intValue());
            Change change=work.get();
            db.update("update test_request set object_id=?,state=?,ver=? where actor_id=? and rkey=?",change.id(),change.state(),change.version(),actor,key);
            return change;
        }
        public void record(long actor,String type,long id,String action,String from,String to,int version,List<Long> users) {
            db.update("insert into test_event(event_key) values(?)",type+"-"+id+"-"+action+"-"+version);
        }
        public void remindAdministrators(String key,long id) { db.update("insert into test_event(event_key) values(?)",key); }
    }
    @BeforeAll void start() {
        ctx=new AnnotationConfigApplicationContext(Config.class);
        db=ctx.getBean(JdbcTemplate.class);
        // Explicitly requires a NEW empty database. No DROP or truncation of existing data.
        db.execute("create table account(id bigint primary key,active int not null)");
        db.execute("create table animal(id bigint primary key)");
        db.execute("insert into animal values(77)");
        db.execute("create table test_photo(actor_id bigint,object_type varchar(32),object_id bigint,photo_id bigint)");
        db.execute("create table test_request(actor_id bigint,rkey varchar(100),op varchar(120),payload varchar(4000),object_id bigint,state varchar(40),ver int,primary key(actor_id,rkey))");
        db.execute("create table test_event(event_key varchar(190) primary key)");
        new ResourceDatabasePopulator(new ClassPathResource("B__clue_rescue.sql"),new ClassPathResource("B__animal_reference.sql")).execute(ctx.getBean(DataSource.class));
        clues=ctx.getBean(ClueService.class); tasks=ctx.getBean(TaskService.class); reads=ctx.getBean(RescueQueries.class);
    }
    @BeforeEach void accounts() {
        base=sequence.getAndAdd(150);
        List<Object[]> batch=new ArrayList<>();
        for(int i=0;i<110;i++) batch.add(new Object[]{base+i,1});
        db.batchUpdate("insert into account(id,active) values(?,?)",batch);
    }
    @AfterAll void stop() {ctx.close(); actor.remove();}
    void user(int offset) {actor.set(new RescuePartners.Actor(base+offset,offset==0,offset>=2));}
    Command cmd(Object... fields) {
        ObjectNode n=JSON.createObjectNode().put("requestKey",UUID.randomUUID().toString());
        for(int i=0;i<fields.length;i+=2) n.set((String)fields[i],JSON.valueToTree(fields[i+1]));
        return new Command(n);
    }
    Command report() { return cmd("species","DOG","region","东区","location","内部地点","foundAt",NOW.toString(),"description",description,"attachmentIds",List.of(""+(base+1))); }
    long submitted() {user(1); return Long.parseLong(clues.submit(report()).id());}
    long verified() {
        long id=submitted(); user(0);
        clues.act(id,"review",cmd("expectedVersion",0,"decision","VERIFIED","publicSummary","东区发现待救助犬"));
        return id;
    }
    long task(long clue) {
        user(0);
        return Long.parseLong(tasks.create(cmd("clueId",""+clue,"region","东区","instructions","联系救助组","priority","NORMAL","collaboratorLimit",2)).id());
    }
    RescuePartners.Change act(long id,String op,int version,Object... args) {
        List<Object> fields=new ArrayList<>(List.of("expectedVersion",version));
        fields.addAll(Arrays.asList(args));
        return tasks.act(id,op,cmd(fields.toArray()));
    }
    void fails(int code,Runnable op) { assertEquals(code,assertThrows(RescueProblem.class,op::run).status); }

    @Test void reportReplayReviewResubmitAndReadViaHttp() throws Exception {
        user(1);
        var mvc=MockMvcBuilders.standaloneSetup(ctx.getBean(RescueController.class)).build();
        Command c=report();
        var response=mvc.perform(post("/api/v1/clues").contentType("application/json").content(c.body().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("PENDING_REVIEW")).andReturn();
        long id=JSON.readTree(response.getResponse().getContentAsByteArray()).at("/data/id").asLong();
        assertEquals(""+id,clues.submit(c).id());
        ((ObjectNode)c.body()).put("description",description+"补充");
        fails(409,()->clues.submit(c));
        user(0); clues.act(id,"review",cmd("expectedVersion",0,"decision","NEEDS_INFO","reason","请补充现场情况以及动物外观信息"));
        user(1); clues.act(id,"supplements",cmd("expectedVersion",1,"description",description+"补充"));
        user(0); clues.act(id,"review",cmd("expectedVersion",2,"decision","VERIFIED","publicSummary","已核实"));
        mvc.perform(get("/api/v1/public/clues/"+id)).andExpect(status().isOk()).andExpect(jsonPath("$.data.public_summary").value("已核实"))
            .andExpect(jsonPath("$.data.detail_location").doesNotExist()).andExpect(jsonPath("$.data.reporter_id").doesNotExist());
        user(3); fails(403,()->reads.clueDetail(id));
        clues.act(id,"follows",cmd()); clues.act(id,"follows",cmd());
        assertEquals(1,db.queryForObject("select count(*) from clue_follow where clue_id=?",Integer.class,id));
    }
    @Test void invalidEvidenceRollsBackAndMergePreservesSource() {
        user(1); Command bad=report(); ((ObjectNode)bad.body()).put("foundAt",NOW.plusSeconds(301).toString());
        fails(400,()->clues.submit(bad));
        Command foreign=report(); ((ObjectNode)foreign.body()).putArray("attachmentIds").add("999");
        fails(403,()->clues.submit(foreign));
        assertEquals(0,db.queryForObject("select count(*) from clue where reporter_id=?",Integer.class,base+1));
        long source=verified(),target=verified(); user(0);
        clues.act(source,"merge",cmd("expectedVersion",1,"targetId",""+target,"reason","重复上报"));
        assertEquals(""+target,reads.clueDetail(source).get("master_id"));
        fails(409,()->clues.act(target,"merge",cmd("expectedVersion",1,"targetId",""+source,"reason","反向合并")));
    }
    @Test void oneHundredClaimsAndOneOwnerQuota() throws Exception {
        long id=task(verified());
        int won=race(100,i->{user(i+2);return attempt(()->act(id,"claim",0));});
        assertEquals(1,won);
        assertEquals(1,db.queryForObject("select count(*) from participant where task_id=? and kind='OWNER' and state='ACTIVE'",Integer.class,id));
        assertEquals(1,db.queryForObject("select count(*) from test_event where event_key=?",Integer.class,"TASK-"+id+"-claim-1"));
        long[] ids=new long[4];
        for(int i=0;i<4;i++) ids[i]=task(verified());
        assertEquals(3,race(4,i->{user(105);return attempt(()->act(ids[i],"claim",0));}));
    }
    boolean attempt(Runnable op) {
        try {op.run();return true;} catch(RescueProblem ex) {assertEquals(409,ex.status);return false;}
    }
    int race(int n,IntPredicate action) throws Exception {
        var pool=Executors.newFixedThreadPool(n); var ready=new CountDownLatch(n); var go=new CountDownLatch(1);
        try {
            var results=new ArrayList<Future<Boolean>>();
            for(int i=0;i<n;i++) {int index=i;results.add(pool.submit(()->{ready.countDown();go.await();return action.test(index);}));}
            assertTrue(ready.await(30,TimeUnit.SECONDS)); go.countDown();
            int count=0; for(var result:results) if(result.get(90,TimeUnit.SECONDS)) count++;
            return count;
        } finally {go.countDown();pool.shutdownNow();}
    }
    @Test void concurrentConfirmAndWithdrawAndNewRegistration() throws Exception {
        long id=task(verified()); user(2);act(id,"claim",0);
        user(3);long reg=Long.parseLong(act(id,"participants",1).id());
        user(4);fails(403,()->tasks.participation(reg,"withdraw",cmd("expectedVersion",0)));
        assertEquals(1,race(2,i->{user(i==0?2:3);return attempt(()->tasks.participation(reg,i==0?"confirm":"withdraw",cmd("expectedVersion",0)));}));
        user(3);
        if("ACTIVE".equals(db.queryForObject("select state from participant where id=?",String.class,reg)))
            tasks.participation(reg,"exit",cmd("expectedVersion",1,"reason","时间冲突"));
        assertNotEquals(""+reg,act(id,"participants",2).id());
    }
    @Test void transferAcceptanceFreezeAndClose() {
        long clue=verified(),id=task(clue);
        user(2);act(id,"claim",0);act(id,"start",1);
        user(1);assertEquals("PROCESSING",clues.act(clue,"withdraw",cmd("expectedVersion",2,"reason","申请终止")).state());
        user(0); act(id,"transfer",2,"ownerId",""+(base+3),"reason","负责人交接");
        user(2); fails(403,()->act(id,"progress",3,"note","旧负责人"));
        user(3);act(id,"start",3);act(id,"progress",4,"note","已到现场");
        act(id,"result",5,"note",description,"resultKind","RESCUED","animalId","77");
        fails(409,()->act(id,"progress",6,"note","验收中修改"));
        user(0);act(id,"acceptance",6,"decision","IN_PROGRESS","reason","请补充救助结果和现场情况");
        user(3);act(id,"result",7,"note",description,"resultKind","RESCUED","animalId","77");
        user(0);act(id,"acceptance",8,"decision","COMPLETED");
        fails(409,()->act(id,"cancel",9,"reason","终态撤销"));
        assertEquals("CLOSED",clues.act(clue,"close",cmd("expectedVersion",3,"reason","救助成功","outcome","RESCUED")).state());
    }
    @Test void progressVisibilityAndCapacityDependOnConfirmedRelationships() {
        long clue=verified(), id=task(clue); user(2);act(id,"claim",0);act(id,"start",1);
        user(3);long reg=Long.parseLong(act(id,"participants",2).id());
        fails(403,()->act(id,"progress",3,"note","待确认报名"));
        user(2);tasks.participation(reg,"confirm",cmd("expectedVersion",0));
        user(3);fails(403,()->act(id,"start",3));
        act(id,"progress",3,"note","内部现场记录","attachmentIds",List.of(""+(base+3)));
        assertEquals(List.of(),reads.publicClue(clue).get("history"));
        long entry=db.queryForObject("select id from task_entry where task_id=? and action='progress'",Long.class,id);
        user(2);act(id,"confirm-progress",4,"entryId",""+entry,"publicSummary","救助人员已到场");
        String projection=reads.publicClue(clue).toString();
        assertTrue(projection.contains("救助人员已到场"));assertFalse(projection.contains("内部现场记录"));
        user(0);Command c=cmd("expectedVersion",5,"reason","终止本次活动");
        tasks.act(id,"cancel",c);
        assertEquals("ENDED",db.queryForObject("select state from participant where id=?",String.class,reg));
        user(3);fails(403,()->reads.clueDetail(clue));
    }
    @Test void withdrawalAndEventFailureAreAtomic() {
        long clue=verified(),id=task(clue);
        // Force an outbox write to fail after the task update; the business transaction must roll back.
        db.update("insert into test_event(event_key) values(?)","TASK-"+id+"-CANCEL-1");
        user(1);Command withdraw=cmd("expectedVersion",1,"reason","现场情况已处理");
        assertThrows(org.springframework.dao.DuplicateKeyException.class,()->clues.act(clue,"withdraw",withdraw));
        assertEquals("VERIFIED",reads.clueDetail(clue).get("state"));
        assertEquals("OPEN",db.queryForObject("select state from rescue_task where id=?",String.class,id));
        db.update("delete from test_event where event_key=?","TASK-"+id+"-CANCEL-1");
        assertEquals("WITHDRAWN",clues.act(clue,"withdraw",withdraw).state());
        assertEquals("CANCELLED",db.queryForObject("select state from rescue_task where id=?",String.class,id));
    }
    @Test void cancelEveryOpenStageKeepsHistoryAndDeduplicatesReminder() {
        for(int stage=0;stage<4;stage++) {
            long id=task(verified());
            if(stage==0) {
                db.update("update rescue_task set open_since=? where id=?",java.sql.Timestamp.from(NOW.minusSeconds(86400)),id);
                assertEquals(1,tasks.remindUnclaimed()); assertEquals(0,tasks.remindUnclaimed());
            }
            int version=0; user(2);
            if(stage>=1) {act(id,"claim",version++); user(3);act(id,"participants",version++); user(2);}
            if(stage>=2) act(id,"start",version++);
            if(stage>=3) act(id,"result",version++,"note",description,"resultKind","NOT_FOUND","noRecordReason","现场未发现");
            int v=version;
            fails(403,()->act(id,"cancel",v,"reason","越权撤销"));
            user(0);fails(400,()->act(id,"cancel",v,"reason",""));
            var c=cmd("expectedVersion",v,"reason","现场情况变化");
            var first=tasks.act(id,"cancel",c);assertEquals(first,tasks.act(id,"cancel",c));
            assertEquals(0,db.queryForObject("select count(*) from participant where task_id=? and active_user is not null",Integer.class,id));
            assertEquals(1,db.queryForObject("select count(*) from task_entry where task_id=? and action='cancel'",Integer.class,id));
        }
    }
}
