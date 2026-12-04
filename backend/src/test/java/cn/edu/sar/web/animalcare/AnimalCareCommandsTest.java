package cn.edu.sar.web.animalcare;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AnimalCareCommandsTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void readsAttachmentIdsForCreate() throws Exception {
        var command = json.readValue("""
            {"typeId":1,"sex":"UNKNOWN","traits":"亲人","source":"社区移交","keeperId":5,
             "attachmentIds":[11],"requestKey":"request-key-1"}
            """, AnimalCareCommands.CreateAnimal.class);

        assertThat(command.attachmentIds()).containsExactly(11L);
        assertThat(command.name()).isNull();
        assertThat(command.taskId()).isNull();
    }

    @Test
    void keepsPhotoIdsAsLegacyAlias() throws Exception {
        var command = json.readValue("""
            {"typeId":1,"sex":"UNKNOWN","traits":"亲人","source":"社区移交","keeperId":5,
             "photoIds":[12],"requestKey":"request-key-2"}
            """, AnimalCareCommands.CreateAnimal.class);

        assertThat(command.attachmentIds()).containsExactly(12L);
    }
}
