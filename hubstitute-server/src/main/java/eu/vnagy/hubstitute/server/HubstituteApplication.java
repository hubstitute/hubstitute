package eu.vnagy.hubstitute.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** The runnable hubstitute server. */
@SpringBootApplication(scanBasePackages = "eu.vnagy.hubstitute")
public class HubstituteApplication {

  public static void main(String[] args) {
    SpringApplication.run(HubstituteApplication.class, args);
  }
}
