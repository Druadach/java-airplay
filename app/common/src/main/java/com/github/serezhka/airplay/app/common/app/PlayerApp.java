package com.github.serezhka.airplay.app.common.app;

import com.github.serezhka.airplay.server.AirPlayServer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PlayerApp {

    private final AirPlayServer airPlayServer;

    public static void launch(Class<?> application, String[] args) {
        new SpringApplicationBuilder(application)
                .initializers(new ExternalPlayerSettings())
                .web(WebApplicationType.NONE)
                .headless(false)
                .run(args);
    }

    public static boolean validate(String[] args, Class<?> player, Class<?> dependency) {
        if (args.length != 1 || !"--validate-player".equals(args[0])) {
            return false;
        }
        // Resolve types without initializing native libraries or starting discovery.
        player.getDeclaredMethods();
        dependency.getDeclaredMethods();
        AirPlayServer.class.getDeclaredMethods();
        SpringApplicationBuilder.class.getDeclaredMethods();
        return true;
    }

    @PostConstruct
    private void postConstruct() throws Exception {
        airPlayServer.start();
    }

    @PreDestroy
    private void preDestroy() {
        airPlayServer.stop();
    }
}
