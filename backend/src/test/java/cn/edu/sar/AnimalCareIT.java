package cn.edu.sar;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.animalcare.AnimalPolicy;
import cn.edu.sar.domain.animalcare.AttachmentPolicy;
import cn.edu.sar.domain.animalcare.CareResponsibilityProvider;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class AnimalCareIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired AnimalRepository animals;
    @Autowired AnimalPolicy animalPolicy;
    @Autowired AttachmentPolicy attachmentPolicy;
    @Autowired CareResponsibilityProvider careResponsibilities;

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
    void oldPublicPhotoLinkIsRejectedAfterRepublish() {
        long publisher = insertAccount();
        long typeId = jdbc.queryForObject("SELECT id FROM animal_type WHERE code='DOG'", Long.class);
        long animalId = insertAnimal(typeId, publisher, "重新发布照片", "AVAILABLE", false);
        long oldPhoto = insertAttachment(publisher, animalId);
        long currentPhoto = insertAttachment(publisher, animalId);

        insertPublication(animalId, 1, publisher, oldPhoto + "," + currentPhoto);
        insertPublication(animalId, 2, publisher, Long.toString(currentPhoto));

        assertThat(attachmentPublicAllowed(oldPhoto)).isFalse();
        assertThat(attachmentPublicAllowed(currentPhoto)).isTrue();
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

    private boolean publicReadAllowed(long animalId) {
        return animalPolicy.decide(new CurrentAccess.Actor(0, Set.of("ANONYMOUS"), "NONE", 0),
            Long.toString(animalId), "READ_PUBLIC").allowed();
    }

    private boolean attachmentPublicAllowed(long attachmentId) {
        return attachmentPolicy.decide(new CurrentAccess.Actor(0, Set.of("ANONYMOUS"), "NONE", 0),
            Long.toString(attachmentId), "READ_PUBLIC").allowed();
    }

    private long insertAttachment(long owner, long animalId) {
        String token = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO attachment(owner_id,object_type,object_id,storage_key,public_key,size_bytes,media_type,created_at,bound_at) "
                + "VALUES(?,?,?,?,?,?,?,NOW(6),NOW(6))",
            owner, "ANIMAL", animalId, "it/" + token + ".jpg", "it/" + token + "-public.jpg", 100, "image/jpeg");
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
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
