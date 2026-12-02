package cn.edu.sar.web.animalcare;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.common.web.PublicRead;
import cn.edu.sar.domain.animalcare.AnimalModels.Attachment;
import cn.edu.sar.domain.animalcare.AttachmentService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** 附件上传与受控读取。原图需对象权限，公开副本只随已发布动物开放。 */
@RestController
@RequestMapping("/api/v1")
public class AttachmentController {
    private final AttachmentService files;
    private final ObjectAuthorization objects;
    public AttachmentController(AttachmentService files, ObjectAuthorization objects) {
        this.files = files; this.objects = objects;
    }
    private long actor(HttpServletRequest request) { return AccessInterceptor.current(request).id(); }

    @PostMapping("/attachments")
    public Object upload(@RequestParam("file") MultipartFile file, HttpServletRequest request) {
        Attachment attachment = files.upload(actor(request), file);
        var data = new LinkedHashMap<String, Object>();
        data.put("id", attachment.id());
        data.put("mediaType", attachment.mediaType());
        data.put("sizeBytes", attachment.sizeBytes());
        data.put("createdAt", attachment.createdAt() == null ? "" : attachment.createdAt().toString());
        return ApiResponse.success(data, request);
    }

    @GetMapping("/attachments/{id}")
    public ResponseEntity<byte[]> read(@PathVariable long id, HttpServletRequest request) {
        objects.require(actor(request), "ATTACHMENT", Long.toString(id), "READ");
        return download(files.read(id, false), false);
    }

    @PublicRead @GetMapping("/public/attachments/{id}")
    public ResponseEntity<byte[]> readPublic(@PathVariable long id) {
        objects.projectPublic("ATTACHMENT", Long.toString(id), Map.of("id", Long.toString(id)));
        return download(files.read(id, true), true);
    }

    private ResponseEntity<byte[]> download(AttachmentService.Download download, boolean publicVariant) {
        String type = download.mediaType() == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : download.mediaType();
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(type))
            .cacheControl(publicVariant ? CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic()
                : CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(download.content());
    }
}
