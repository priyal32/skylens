package skylens.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SkylensApplication {

    public static void main(String[] args) {
        SpringApplication.run(SkylensApplication.class, args);
    }

}
