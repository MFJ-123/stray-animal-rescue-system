package cn.edu.sar.web.animalcare;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.domain.animalcare.AnimalCareService;
import cn.edu.sar.web.animalcare.AnimalCareCommands.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** C4 动物档案、照护记录、交接、发布与归档接口。 */
@RestController
@RequestMapping("/api/v1")
public class AnimalCareController {
    private final AnimalCareService care;
    public AnimalCareController(AnimalCareService care) { this.care = care; }
    private long actor(HttpServletRequest request) { return AccessInterceptor.current(request).id(); }
    private Object ok(Object data, HttpServletRequest request) { return ApiResponse.success(data, request); }

    @GetMapping("/animals/types")
    public Object types(HttpServletRequest request) { return ok(care.types(), request); }

    @GetMapping("/animals/eligible-keepers")
    public Object eligibleKeepers(HttpServletRequest request) { return ok(care.eligibleKeepers(actor(request)), request); }

    @GetMapping("/public/animals")
    public Object publicList(@RequestParam(required = false) @Positive Long typeId,
                             @RequestParam(defaultValue = "") @Size(max = 50) String keyword,
                             @RequestParam(defaultValue = "") @Size(max = 32) String region,
                             @RequestParam(defaultValue = "") @Pattern(regexp = "|CARE|AVAILABLE|RESERVED|ADOPTED|PAUSED|ARCHIVED") String state,
                             @RequestParam(defaultValue = "PUBLISHED") @Pattern(regexp = "PUBLISHED|UPDATED") String sort,
                             @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                             @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize,
                             HttpServletRequest request) {
        return ok(care.publicList(typeId, keyword, region, state, sort, page, pageSize), request);
    }

    @GetMapping("/public/animals/{id}")
    public Object publicDetail(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(care.publicDetail(id), request);
    }

    @GetMapping("/animals")
    public Object list(@RequestParam(defaultValue = "") @Pattern(regexp = "|CARE|AVAILABLE|RESERVED|ADOPTED|PAUSED|ARCHIVED") String state,
                       @RequestParam(required = false) @Positive Long typeId,
                       @RequestParam(defaultValue = "") @Size(max = 50) String keyword,
                       @RequestParam(defaultValue = "false") boolean includeArchived,
                       @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                       @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize,
                       HttpServletRequest request) {
        return ok(care.list(actor(request), state, typeId, keyword, page, pageSize, includeArchived), request);
    }

    @GetMapping("/animals/{id}")
    public Object detail(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(care.detail(actor(request), id), request);
    }

    @PostMapping("/animals")
    public Object create(@RequestBody @Valid CreateAnimal input, HttpServletRequest request) {
        return ok(care.create(actor(request), input.typeId(), input.name(), input.sex(), input.birthDate(),
            input.ageEstimate(), input.traits(), input.source(), input.taskId(), input.keeperId(),
            list(input.attachmentIds()), input.region(), input.requestKey()), request);
    }

    @PostMapping("/animals/{id}/photos")
    public Object addPhotos(@PathVariable @Positive long id, @RequestBody @Valid AddPhotos input, HttpServletRequest request) {
        return ok(care.addPhotos(actor(request), id, list(input.attachmentIds()), input.requestKey()), request);
    }

    @GetMapping("/animals/{id}/photos")
    public Object photos(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(care.photos(actor(request), id), request);
    }

    @PostMapping("/tasks/{taskId}/animals")
    public Object link(@PathVariable @Positive long taskId, @RequestBody @Valid LinkAnimal input, HttpServletRequest request) {
        return ok(care.linkTask(actor(request), taskId, input.animalId(), input.expectedVersion(), input.requestKey()), request);
    }

    @GetMapping("/animals/{id}/care-logs")
    public Object careLogs(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(care.careLogs(actor(request), id), request);
    }

    @PostMapping("/animals/{id}/care-logs")
    public Object addCareLog(@PathVariable @Positive long id, @RequestBody @Valid CareLog input, HttpServletRequest request) {
        return ok(care.addCareLog(actor(request), id, input.date(), input.kind(), input.detail(), input.source(),
            input.replacesId(), list(input.attachmentIds()), input.requestKey()), request);
    }

    @GetMapping("/animals/{id}/transfers")
    public Object transfers(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(care.transfers(actor(request), id), request);
    }

    @GetMapping("/care-transfers/mine")
    public Object myPendingTransfers(HttpServletRequest request) {
        return ok(care.myPendingTransfers(actor(request)), request);
    }

    @PostMapping("/care-transfers")
    public Object createTransfer(@RequestBody @Valid CreateTransfer input, HttpServletRequest request) {
        return ok(care.createTransfer(actor(request), input.animalId(), input.toId(), input.requestKey()), request);
    }

    @PostMapping("/care-transfers/{id}/confirm")
    public Object confirmTransfer(@PathVariable @Positive long id, @RequestBody @Valid ConfirmTransfer input, HttpServletRequest request) {
        return ok(care.confirmTransfer(actor(request), id, input.expectedVersion(), input.requestKey()), request);
    }

    @PostMapping("/care-transfers/{id}/cancel")
    public Object cancelTransfer(@PathVariable @Positive long id, @RequestBody @Valid CancelTransfer input, HttpServletRequest request) {
        return ok(care.cancelTransfer(actor(request), id, input.reason(), input.expectedVersion(), input.requestKey()), request);
    }

    @PostMapping("/animals/{id}/publish")
    public Object publish(@PathVariable @Positive long id, @RequestBody @Valid Publish input, HttpServletRequest request) {
        return ok(care.publish(actor(request), id, input.terms(), input.traits(), input.careNotes(),
            list(input.publicPhotoIds()), input.expectedVersion(), input.requestKey()), request);
    }

    @PostMapping("/animals/{id}/publication-status")
    public Object publicationStatus(@PathVariable @Positive long id, @RequestBody @Valid PublicationStatus input, HttpServletRequest request) {
        return ok(care.changePublication(actor(request), id, input.action(), input.reason(), input.expectedVersion(), input.requestKey()), request);
    }

    @PostMapping("/animals/{id}/death-reports")
    public Object reportDeath(@PathVariable @Positive long id, @RequestBody @Valid DeathReport input, HttpServletRequest request) {
        return ok(care.reportDeath(actor(request), id, input.occurredAt(), input.fact(),
            list(input.attachmentIds()), input.requestKey()), request);
    }

    @GetMapping("/animals/{id}/death-reports")
    public Object deathReports(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(care.deathReports(actor(request), id), request);
    }

    @PostMapping("/animals/{id}/death-review")
    public Object reviewDeath(@PathVariable @Positive long id, @RequestBody @Valid DeathReview input, HttpServletRequest request) {
        return ok(care.reviewDeath(actor(request), id, input.reportId(), input.decision(), input.basis(),
            list(input.attachmentIds()), input.expectedVersion(), input.requestKey()), request);
    }

    @GetMapping("/animals/{id}/blockers")
    public Object blockers(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(Map.of("blockers", care.blockersOf(actor(request), id)), request);
    }

    @PostMapping("/animals/{id}/archive")
    public Object archive(@PathVariable @Positive long id, @RequestBody @Valid Archive input, HttpServletRequest request) {
        return ok(care.archive(actor(request), id, input.reason(), input.expectedVersion(), input.requestKey()), request);
    }

    private static java.util.List<String> list(java.util.List<Long> values) {
        return values == null ? null : values.stream().map(String::valueOf).toList();
    }
}
