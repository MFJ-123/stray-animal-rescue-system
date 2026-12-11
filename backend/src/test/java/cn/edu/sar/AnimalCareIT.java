package cn.edu.sar;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.access.SessionService;
import jakarta.servlet.http.Cookie;
import cn.edu.sar.domain.animalcare.AnimalPolicy;
import cn.edu.sar.domain.animalcare.AnimalCareService;
import cn.edu.sar.domain.animalcare.CareResponsibilityProvider;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AnimalCareIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired AnimalRepository animals;
    @Autowired AnimalPolicy animalPolicy;
    @Autowired AnimalCareService care;
    @Autowired CareResponsibilityProvider careResponsibilities;
    @Autowired MockMvc mvc;
    @Autowired SessionService sessions;
    @Autowired AccessService access;
    @Value("${sar.attachments.root:./data/attachments}") String attachmentsRoot;

    @Test
    void deathConfirmedAnimalLeavesPublicListCountAndDetailTogether() {
        long typeId = jdbc.queryForObject("SELECT id FROM animal_type WHERE code='DOG'", Long.class);
        long before = animals.publicCount(null, "");
        long animalId = insertAnimal(typeId, null, "公开小黑", "AVAILABLE", false);

        var publicIds = animals.publicList(null, "", 0, 100).stream().map(a -> a.id()).toList();
        assertThat(publicIds.contains(animalId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT state FROM animal WHERE id=?", String.class, animalId)).isEqualTo("AVAILABLE");
        assertThat(jdbc.queryForObject("SELECT death_confirmed FROM animal WHERE id=?", Boolean.class, animalId)).isFalse();
        assertThat(animals.publicCount(null, "")).isEqualTo(before + 1);
        assertThat(publicReadAllowed(animalId)).isTrue();

        jdbc.update("UPDATE animal SET death_confirmed=TRUE, updated_at=NOW(6) WHERE id=?", animalId);

        var publicIdsAfterDeath = animals.publicList(null, "", 0, 100).stream().map(a -> a.id()).toList();
        assertThat(publicIdsAfterDeath.contains(animalId)).isFalse();
        assertThat(animals.publicCount(null, "")).isEqualTo(before);
        assertThat(publicReadAllowed(animalId)).isFalse();
    }

    @Test
    void publicAttachmentHttpUsesNoStoreAndRejectsOldRepublishedPhoto() throws Exception {
        String readerName = "rd" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        access.register(readerName, "ReaderTest123", "普通用户");
        Cookie reader = new Cookie(SessionService.COOKIE, sessions.login(readerName, "ReaderTest123", readerName).token());
        long publisher = insertAccount();
        long typeId = jdbc.queryForObject("SELECT id FROM animal_type WHERE code='DOG'", Long.class);
        long animalId = insertAnimal(typeId, publisher, "重新发布照片", "AVAILABLE", false);
        long oldPhoto = insertAttachment(publisher, animalId);
        long currentPhoto = insertAttachment(publisher, animalId);

        insertPublication(animalId, 1, publisher, oldPhoto + "," + currentPhoto);
        insertPublication(animalId, 2, publisher, Long.toString(currentPhoto));
        Path oldFile = writePublicFile(oldPhoto);
        Path currentFile = writePublicFile(currentPhoto);

        try {
            mvc.perform(get("/api/v1/public/attachments/{id}", currentPhoto).cookie(reader))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
            mvc.perform(get("/api/v1/public/attachments/{id}", oldPhoto).cookie(reader))
                .andExpect(status().isForbidden());
        } finally {
            Files.deleteIfExists(oldFile);
            Files.deleteIfExists(currentFile);
        }
    }

    @Test
    void keeperOptionsReflectCurrentRolesAndVolunteerQualification() throws Exception {
        String account = "ka" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long manager = Long.parseLong(access.register(account, "KeeperTest123", "照护测试管理员").id());
        jdbc.update("INSERT INTO role_grant(user_id,role) VALUES (?,'SYSTEM_ADMIN'),(?,'RESCUE_ADMIN')", manager, manager);
        Cookie session = new Cookie(SessionService.COOKIE, sessions.login(account, "KeeperTest123", account).token());

        long revoked = insertAccount();
        long volunteer = insertAccount();
        jdbc.update("UPDATE account SET volunteer_state='NONE' WHERE id=?", revoked);
        jdbc.update("INSERT INTO role_grant(user_id,role) VALUES (?,'RESCUE_ADMIN'),(?,'RESCUE_ADMIN')", revoked, volunteer);

        String url = "/api/v1/animals/eligible-keepers";
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).cookie(session)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.id == '" + revoked + "')].volunteer").value(hasItem(false)))
            .andExpect(jsonPath("$.data[?(@.id == '" + volunteer + "')].volunteer").value(hasItem(true)));

        access.roles(manager, revoked, List.of("ADOPTION_ADMIN"), access.me(revoked).version(),
            "撤销救助管理员角色并保留领养管理角色", "keeper-options");
        access.roles(manager, volunteer, List.of(), access.me(volunteer).version(),
            "撤销管理角色，保留有效志愿者资格", "keeper-options");
        mvc.perform(get(url).cookie(session)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.id == '" + revoked + "')]").isEmpty())
            .andExpect(jsonPath("$.data[?(@.id == '" + volunteer + "')].volunteer").value(hasItem(true)));
    }

    @Test
    void careResponsibilityDisappearsAfterKeeperChangesAndSkipsConfirmedDeath() {
        long firstKeeper = insertAccount();
        long secondKeeper = insertAccount();
        long typeId = jdbc.queryForObject("SELECT id FROM animal_type WHERE code='DOG'", Long.class);
        long animalId = insertAnimal(typeId, firstKeeper, "照护小黑", "CARE", false);
        long deadAnimalId = insertAnimal(typeId, firstKeeper, "已确认死亡", "CARE", true);

        var firstOpen = careResponsibilities.findOpen(firstKeeper).stream().map(r -> Long.parseLong(r.objectId())).toList();
        assertThat(firstOpen.contains(animalId)).isTrue();
        assertThat(firstOpen.contains(deadAnimalId)).isFalse();

        jdbc.update("UPDATE animal SET keeper_id=?, updated_at=NOW(6) WHERE id=?", secondKeeper, animalId);

        var firstAfterTransfer = careResponsibilities.findOpen(firstKeeper).stream()
            .map(r -> Long.parseLong(r.objectId())).toList();
        var secondAfterTransfer = careResponsibilities.findOpen(secondKeeper).stream()
            .map(r -> Long.parseLong(r.objectId())).toList();
        assertThat(firstAfterTransfer.contains(animalId)).isFalse();
        assertThat(secondAfterTransfer.contains(animalId)).isTrue();
    }

    @Test
    void pendingTransferIsVisibleToBothPartiesUntilBothConfirm() {
        long from = insertAccount(), to = insertAccount(), other = insertAccount();
        long type = jdbc.queryForObject("SELECT id FROM animal_type WHERE code='DOG'", Long.class);
        long animal = insertAnimal(type, from, "交接测试", "CARE", false);
        var now = java.time.Instant.now();
        long transfer = animals.insertTransfer(animal, from, to, now);
        assertThat(animals.pendingTransfersFor(from)).hasSize(1);
        assertThat(animals.pendingTransfersFor(to)).hasSize(1);
        assertThat(animals.pendingTransfersFor(other)).isEmpty();
        care.confirmTransfer(from, transfer, 0, UUID.randomUUID().toString());
        assertThat(animals.find(animal, false).keeperId()).isEqualTo(from);
        assertThat(animals.pendingTransfersFor(to).get(0).fromAt()).isNotNull();
        care.confirmTransfer(to, transfer, animals.transfer(transfer, false).version(), UUID.randomUUID().toString());
        assertThat(animals.find(animal, false).keeperId()).isEqualTo(to);
        assertThat(animals.pendingTransfersFor(from)).isEmpty();
        assertThat(animals.pendingTransfersFor(to)).isEmpty();

        long cancelled = animals.insertTransfer(animal, to, from, now);
        animals.cancelTransfer(cancelled, "取消本次交接", now);
        assertThat(animals.transfer(cancelled, false).state()).isEqualTo("CANCELLED");
        assertThat(animals.find(animal, false).keeperId()).isEqualTo(to);
    }

    private boolean publicReadAllowed(long animalId) {
        return animalPolicy.decide(new CurrentAccess.Actor(0, Set.of("ANONYMOUS"), "NONE", 0),
            Long.toString(animalId), "READ_PUBLIC").allowed();
    }

    private long insertAttachment(long owner, long animalId) {
        String token = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO attachment(owner_id,object_type,object_id,storage_key,public_key,size_bytes,media_type,created_at,bound_at) "
                + "VALUES(?,?,?,?,?,?,?,NOW(6),NOW(6))",
            owner, "ANIMAL", animalId, "it/" + token + ".jpg", "it/" + token + "-public.jpg", 100, "image/jpeg");
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private Path writePublicFile(long attachmentId) throws IOException {
        String key = jdbc.queryForObject("SELECT public_key FROM attachment WHERE id=?", String.class, attachmentId);
        Path path = Path.of(attachmentsRoot).toAbsolutePath().normalize().resolve(key);
        Files.createDirectories(path.getParent());
        Files.write(path, new byte[]{1, 2, 3});
        return path;
    }

    private void insertPublication(long animalId, long revision, long publisher, String photoIds) {
        jdbc.update("INSERT INTO terms_version(animal_id,revision,content,traits,care_notes,public_photos,publisher_id,published_at) "
                + "VALUES(?,?,?,?,?,?,?,NOW(6))",
            animalId, revision, "领养条件测试内容", "性格观察", "照护说明", photoIds, publisher);
    }

    private long insertAccount() {
        String login = "it" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update("INSERT INTO account(account,password_hash,nickname,contact,volunteer_state,active,auth_version,version,created_at) "
            + "VALUES(?,?,?,?,?,?,?,?,NOW(6))", login, "x", "测试用户", "", "ACTIVE", true, 0, 0);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long insertAnimal(long typeId, Long keeperId, String name, String state, boolean deathConfirmed) {
        jdbc.update("INSERT INTO animal(type_id,keeper_id,name,source,state,death_confirmed,created_at,updated_at) "
            + "VALUES(?,?,?,?,?,?,NOW(6),NOW(6))", typeId, keeperId, name, "测试来源", state, deathConfirmed);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
