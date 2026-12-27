package skylens.backend;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "skylens.kafka.consumer.enabled=false",
        "skylens.kafka.auto-create-topics=false"
})
class SkylensApplicationTests {

    @Test
    void contextLoads() {
    }

}
