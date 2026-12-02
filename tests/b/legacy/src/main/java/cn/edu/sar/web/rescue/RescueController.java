package cn.edu.sar.web.rescue;

import cn.edu.sar.domain.clue.ClueService;
import cn.edu.sar.domain.rescue.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class RescueController {
    private final ClueService clues;
    private final TaskService tasks;
    private final RescueQueries reads;
    private final RescuePartners partners;
    public RescueController(ClueService clues,TaskService tasks,RescueQueries reads,RescuePartners partners) {
        this.clues=clues; this.tasks=tasks; this.reads=reads; this.partners=partners;
    }
    private Map<String,Object> ok(Object value) {
        return Map.of("code","OK","message","操作成功","data",value,"requestId",partners.requestId());
    }
    @ExceptionHandler(RescueProblem.class)
    public ResponseEntity<?> problem(RescueProblem e) {
        String code=switch(e.status) { case 400 -> "INVALID_ARGUMENT"; case 403 -> "FORBIDDEN"; case 404 -> "NOT_FOUND"; default -> "STATE_CONFLICT"; };
        return ResponseEntity.status(e.status).body(Map.of("code",code,"message",e.getMessage(),"requestId",partners.requestId()));
    }
    @GetMapping({"/public/clues","/me/clues","/admin/clues","/tasks"})
    public Object list(jakarta.servlet.http.HttpServletRequest request,
            @RequestParam(defaultValue="") String species,@RequestParam(defaultValue="") String region,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="latest") String sort,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        String scope=switch(request.getRequestURI().substring(request.getContextPath().length())) {
            case "/api/v1/public/clues" -> "public"; case "/api/v1/me/clues" -> "mine";
            case "/api/v1/admin/clues" -> "review"; default -> "tasks";
        };
        return ok(reads.list(scope,species,region,status,keyword,sort,page,pageSize));
    }
    @GetMapping("/public/clues/{id}") public Object publicClue(@PathVariable long id) { return ok(reads.publicClue(id)); }
    @GetMapping("/clues/{id}") public Object clue(@PathVariable long id) { return ok(reads.clueDetail(id)); }
    @GetMapping("/clues/{id}/candidates") public Object candidates(@PathVariable long id) {return ok(reads.candidates(id));}
    @GetMapping("/tasks/{id}") public Object task(@PathVariable long id) { return ok(reads.taskDetail(id)); }
    @PostMapping("/clues") public Object submit(@RequestBody JsonNode body) { return ok(clues.submit(new Command(body))); }
    @PostMapping("/tasks") public Object create(@RequestBody JsonNode body) { return ok(tasks.create(new Command(body))); }
    @PostMapping("/clues/{id}/{action:review|supplements|withdraw|merge|close|reopen|follows}")
    public Object clueAction(@PathVariable long id,@PathVariable String action,@RequestBody JsonNode body) {
        return ok(clues.act(id,action,new Command(body)));
    }
    @DeleteMapping("/clues/{id}/follows/current")
    public Object unfollow(@PathVariable long id,@RequestBody JsonNode body) { return ok(clues.act(id,"unfollow",new Command(body))); }
    @PostMapping("/tasks/{id}/{action:claim|participants|start|progress|confirm-progress|transfer|owner-exit|result|acceptance|cancel|priority}")
    public Object taskAction(@PathVariable long id,@PathVariable String action,@RequestBody JsonNode body) {
        return ok(tasks.act(id,action,new Command(body)));
    }
    @PostMapping("/participants/{id}/{action:confirm|reject|withdraw|exit}")
    public Object participant(@PathVariable long id,@PathVariable String action,@RequestBody JsonNode body) {
        return ok(tasks.participation(id,action,new Command(body)));
    }
}
