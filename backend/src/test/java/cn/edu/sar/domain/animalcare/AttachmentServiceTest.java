package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.animalcare.AnimalModels.Attachment;
import cn.edu.sar.persistence.animalcare.AttachmentRepository;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AttachmentServiceTest {
    @TempDir Path root;
    private AttachmentRepository repo;
    private AttachmentService service;
    private final Instant now = Instant.parse("2026-12-02T04:00:00Z");

    @BeforeEach
    void setUp() {
        repo = mock(AttachmentRepository.class);
        service = new AttachmentService(repo, Clock.fixed(now, ZoneOffset.UTC), root.toString());
    }

    private byte[] png(int width, int height) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private Attachment attachment(String mediaType, boolean publicCopy) {
        return new Attachment("7", "5", "ANIMAL", "9", mediaType, 100, publicCopy, now);
    }

    @Test
    void acceptsRealPngAndStoresPrivateKey() throws Exception {
        when(repo.insert(eq(5L), anyString(), anyLong(), eq("image/png"), any())).thenReturn(7L);
        when(repo.find(7, false)).thenReturn(attachment("image/png", false));
        var file = new MockMultipartFile("file", "p.png", "image/png", png(32, 32));

        Attachment saved = service.upload(5, file);

        assertThat(saved.id()).isEqualTo("7");
        var keys = Files.walk(root).filter(Files::isRegularFile).toList();
        assertThat(keys).hasSize(1);
        assertThat(keys.get(0).getFileName().toString()).endsWith(".png");
    }

    @Test
    void rejectsOversizeWrongTypeAndFakeImage() throws Exception {
        var oversize = new MockMultipartFile("file", "big.jpg", "image/jpeg", new byte[5 * 1024 * 1024 + 1]);
        assertThatThrownBy(() -> service.upload(5, oversize))
            .isInstanceOf(BusinessException.class).hasMessageContaining("5 MB");

        var gif = new MockMultipartFile("file", "a.gif", "image/gif", png(20, 20));
        assertThatThrownBy(() -> service.upload(5, gif)).isInstanceOf(BusinessException.class).hasMessageContaining("JPEG 或 PNG");

        var fake = new MockMultipartFile("file", "fake.png", "image/png", "not an image".getBytes());
        assertThatThrownBy(() -> service.upload(5, fake)).isInstanceOf(BusinessException.class).hasMessageContaining("可识别");
        verify(repo, never()).insert(anyLong(), anyString(), anyLong(), anyString(), any());
    }

    @Test
    void createsMetadataFreeJpegPublicCopy() throws Exception {
        String key = "2026/12/source.png";
        Path source = root.resolve(key);
        Files.createDirectories(source.getParent());
        Files.write(source, png(40, 30));
        when(repo.find(7, true)).thenReturn(attachment("image/png", false));
        when(repo.storageKey(7)).thenReturn(key);

        service.createPublicCopy(7);

        Path publicFile = root.resolve("2026/12/source-public.jpg");
        assertThat(publicFile).exists();
        BufferedImage copy = ImageIO.read(publicFile.toFile());
        assertThat(copy).isNotNull();
        assertThat(copy.getWidth()).isEqualTo(40);
        verify(repo).setPublicKey(7, "2026/12/source-public.jpg");
    }

    @Test
    void cleanupRemovesOnlyExpiredDrafts() throws Exception {
        String key = "2026/11/old.jpg";
        Path file = root.resolve(key);
        Files.createDirectories(file.getParent());
        Files.write(file, png(18, 18));
        when(repo.unboundBefore(now.minusSeconds(24 * 3600))).thenReturn(List.of(new long[]{7}));
        when(repo.find(7, false)).thenReturn(attachment("image/jpeg", false));
        when(repo.storageKey(7)).thenReturn(key);

        assertThat(service.cleanup()).isEqualTo(1);
        assertThat(file).doesNotExist();
        verify(repo).delete(7);
    }

    @Test
    void parsesDistinctIdsAndRejectsInvalidValues() {
        assertThat(service.parseIds(List.of("1", "2", "1"))).containsExactly(1L, 2L);
        assertThat(service.parseIds(null)).isEmpty();
        assertThatThrownBy(() -> service.parseIds(List.of("x"))).isInstanceOf(BusinessException.class);
    }
}
