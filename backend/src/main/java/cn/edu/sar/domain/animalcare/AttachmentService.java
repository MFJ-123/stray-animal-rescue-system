package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.animalcare.AnimalModels.Attachment;
import cn.edu.sar.persistence.animalcare.AttachmentRepository;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** 受控附件：只保存服务端私有键，前端永远拿不到本机路径。 */
@Service
public class AttachmentService {
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    public static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png");
    public static final int MAX_PHOTOS = 6;
    private static final DateTimeFormatter FOLDER = DateTimeFormatter.ofPattern("yyyy/MM");
    private final AttachmentRepository repo;
    private final Clock clock;
    private final Path root;
    public AttachmentService(AttachmentRepository repo, Clock clock,
                             @Value("${sar.attachments.root:./data/attachments}") String root) {
        this.repo = repo; this.clock = clock; this.root = Path.of(root).toAbsolutePath().normalize();
    }

    public Attachment upload(long actor, MultipartFile file) {
        if (file == null || file.isEmpty()) throw invalid("请选择要上传的图片");
        if (file.getSize() > MAX_BYTES) throw invalid("单张图片不能超过 5 MB");
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        if (!IMAGE_TYPES.contains(type)) throw invalid("只接受 JPEG 或 PNG 图片");
        byte[] bytes;
        try { bytes = file.getBytes(); } catch (IOException failure) { throw invalid("图片读取失败，请重新选择"); }
        BufferedImage image = decode(bytes);
        if (image.getWidth() < 16 || image.getHeight() < 16 || image.getWidth() > 12000 || image.getHeight() > 12000)
            throw invalid("图片尺寸不在允许范围内");
        String extension = type.equals("image/png") ? "png" : "jpg";
        String key = clock.instant().atZone(ZoneOffset.UTC).format(FOLDER) + "/" + UUID.randomUUID() + "." + extension;
        Path target = resolve(key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException failure) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "附件存储暂时不可用，请稍后重试");
        }
        long id = repo.insert(actor, key, bytes.length, type, clock.instant());
        return repo.find(id, false);
    }

    /** 绑定到业务对象；只能绑定本人上传且尚未绑定的附件。 */
    public void bind(long actor, List<Long> ids, String objectType, long objectId) {
        for (long id : ids) {
            Attachment attachment = repo.find(id, true);
            if (attachment == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ATTACHMENT_NOT_FOUND", "附件不存在或已被移除");
            if (!attachment.ownerId().equals(Long.toString(actor)))
                throw new BusinessException(HttpStatus.FORBIDDEN, "ATTACHMENT_FORBIDDEN", "只能使用本人上传的附件");
            if (attachment.objectType() != null && !(attachment.objectType().equals(objectType) && attachment.objectId().equals(Long.toString(objectId))))
                throw new BusinessException(HttpStatus.CONFLICT, "ATTACHMENT_BOUND", "附件已绑定其他业务对象");
        }
        int bound = repo.bindMany(ids, actor, objectType, objectId, clock.instant());
        if (bound != ids.size()) throw new BusinessException(HttpStatus.CONFLICT, "ATTACHMENT_STATE_CHANGED", "附件状态已变化，请刷新后重试");
    }

    public List<Long> parseIds(List<String> values) {
        if (values == null) return List.of();
        return values.stream().map(value -> {
            try { return Long.parseLong(value); }
            catch (NumberFormatException invalid) { throw invalid("附件编号格式不正确"); }
        }).distinct().toList();
    }

    public record Download(byte[] content, String mediaType) {}

    public Download read(long id, boolean publicVariant) {
        Attachment attachment = repo.find(id, false);
        if (attachment == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ATTACHMENT_NOT_FOUND", "附件不存在或已被移除");
        String key = publicVariant ? repo.publicKey(id) : repo.storageKey(id);
        if (key == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ATTACHMENT_NOT_FOUND", "该附件没有可用的公开副本");
        try {
            Path path = resolve(key);
            if (!Files.isReadable(path)) throw new BusinessException(HttpStatus.NOT_FOUND, "ATTACHMENT_NOT_FOUND", "附件文件已不可用");
            return new Download(Files.readAllBytes(path), publicVariant ? "image/jpeg" : attachment.mediaType());
        } catch (IOException failure) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "附件读取失败，请稍后重试");
        }
    }

    /** 生成去除 EXIF/定位元数据的公开副本，原图保持受控。 */
    public void createPublicCopy(long id) {
        Attachment attachment = repo.find(id, true);
        if (attachment == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ATTACHMENT_NOT_FOUND", "附件不存在或已被移除");
        if (attachment.publicCopy()) return;
        String sourceKey = repo.storageKey(id);
        String publicKey = sourceKey.replaceAll("\\.[A-Za-z0-9]+$", "") + "-public.jpg";
        try {
            byte[] original = Files.readAllBytes(resolve(sourceKey));
            BufferedImage image = decode(original);
            BufferedImage flattened = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = flattened.createGraphics();
            try {
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, flattened.getWidth(), flattened.getHeight());
                graphics.drawImage(image, 0, 0, null);
            } finally { graphics.dispose(); }
            Path target = resolve(publicKey);
            Files.createDirectories(target.getParent());
            ImageIO.write(flattened, "jpg", target.toFile());
        } catch (IOException failure) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "公开图片生成失败，请稍后重试");
        }
        repo.setPublicKey(id, publicKey);
    }

    /** 清理超过 24 小时仍未绑定业务的临时附件。 */
    public int cleanup() {
        Instant cutoff = clock.instant().minusSeconds(24 * 3600);
        int removed = 0;
        for (long[] row : repo.unboundBefore(cutoff)) {
            Attachment attachment = repo.find(row[0], false);
            if (attachment == null) continue;
            try { Files.deleteIfExists(resolve(repo.storageKey(row[0]))); } catch (IOException ignored) { /* 文件缺失不阻塞清理 */ }
            repo.delete(row[0]);
            removed++;
        }
        return removed;
    }

    private Path resolve(String key) {
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root)) throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ATTACHMENT", "附件键不合法");
        return path;
    }

    private BufferedImage decode(byte[] bytes) {
        try (InputStream input = new ByteArrayInputStream(bytes)) {
            BufferedImage image = ImageIO.read(input);
            if (image == null) throw invalid("文件不是可识别的 JPEG 或 PNG 图片");
            return image;
        } catch (IOException failure) {
            throw invalid("文件不是可识别的 JPEG 或 PNG 图片");
        }
    }

    private BusinessException invalid(String message) {
        return new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ATTACHMENT", message);
    }
}
