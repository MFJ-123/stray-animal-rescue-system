package cn.edu.sar.web.operations;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.domain.operations.MessageService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** 站内消息与未读数（SAR-SYS-0036）。 */
@RestController
@RequestMapping("/api/v1/messages")
public class MessageController {
    private final MessageService messages;
    public MessageController(MessageService messages) { this.messages = messages; }
    @GetMapping
    public Object inbox(@RequestParam(required = false) Boolean read, @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                        @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        long actor = AccessInterceptor.current(request).id();
        return ApiResponse.success(messages.inbox(actor, read, page, pageSize), request);
    }
    @PostMapping("/{id}/read")
    public Object read(@PathVariable @Positive long id, HttpServletRequest request) {
        messages.markRead(AccessInterceptor.current(request).id(), id);
        return ApiResponse.success(Map.of("read", true), request);
    }
    @PostMapping("/read-all")
    public Object readAll(HttpServletRequest request) {
        return ApiResponse.success(Map.of("marked", messages.markAllRead(AccessInterceptor.current(request).id())), request);
    }
}
