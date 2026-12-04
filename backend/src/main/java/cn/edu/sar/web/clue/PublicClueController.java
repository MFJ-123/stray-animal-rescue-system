package cn.edu.sar.web.clue;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.web.PublicRead;
import cn.edu.sar.domain.clue.ClueService;
import cn.edu.sar.domain.clue.ClueService.PublicPage;
import cn.edu.sar.persistence.clue.ClueRepository.PublicFilter;
import cn.edu.sar.persistence.clue.ClueRepository.PublicSort;
import cn.edu.sar.persistence.clue.ClueRepository.State;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.web.bind.annotation.*;
import static cn.edu.sar.domain.b.BCommands.*;

@RestController
@RequestMapping("/api/v1/public/clues")
public class PublicClueController {
    public enum Sort { published, updated }

    private final ClueService clues;

    public PublicClueController(ClueService clues) { this.clues = clues; }

    @PublicRead
    @GetMapping
    public ApiResponse<PublicPage> list(@RequestParam(required=false) @Size(max=32) String region,
                                       @RequestParam(required=false) String typeId, @RequestParam(required=false) State state,
                                       @RequestParam(required=false) @Size(max=100) String keyword,
                                       @RequestParam(defaultValue="published") Sort sort,
                                       @RequestParam(defaultValue="1") @Min(1) int page,
                                       @RequestParam(defaultValue="20") @Min(1) @Max(50) int pageSize,
                                       HttpServletRequest request) {
        var filter = new PublicFilter(region, optionalId(typeId), state, keyword,
            sort == Sort.updated ? PublicSort.UPDATED : PublicSort.PUBLISHED, page, pageSize);
        return ApiResponse.success(clues.publicList(filter), request);
    }

    @PublicRead
    @GetMapping("/{clueId}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable String clueId, HttpServletRequest request) {
        return ApiResponse.success(clues.publicDetail(parseId(clueId)), request);
    }
}
