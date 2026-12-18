package com.github.serezhka.airplay.app.common.app.config;

import com.github.serezhka.airplay.client.cast.MirrorCaster;
import com.github.serezhka.airplay.app.common.app.menu.SystemTrayMenu;
import com.github.serezhka.airplay.app.common.control.LocalControlServer;
import com.github.serezhka.airplay.app.common.dump.DumpConfig;
import com.github.serezhka.airplay.app.common.lifecycle.ApplicationShutdown;
import com.github.serezhka.airplay.server.AirPlayConfig;
import com.github.serezhka.airplay.server.AirPlayServer;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.app.common.display.FullscreenController;
import org.springframework.beans.factory.ObjectProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
public class PlayerConfig {

    @Bean
    @ConditionalOnMissingBean(CastSourcePolicy.class)
    CastSourcePolicy castSourcePolicy() {
        return CastSourcePolicy.NATIVE_PLAYER;
    }

    @Bean
    @ConfigurationProperties(prefix = "client")
    ClientCastProperties clientCastProperties(CastSourcePolicy castSourcePolicy) {
        return new ClientCastProperties(castSourcePolicy);
    }

    @Bean
    @ConfigurationProperties(prefix = "airplay")
    public AirPlayConfig airPlayConfig() {
        return new AirPlayConfig();
    }

    @Bean
    @ConfigurationProperties(prefix = "dump")
    public DumpConfig dumpConfig() {
        return new DumpConfig();
    }

    @Bean(destroyMethod = "close")
    public MirrorCaster mirrorCaster(AirPlayConfig airPlayConfig, ClientCastProperties cast) {
        if (!cast.videoEnabled() && !cast.audioEnabled()) {
            log.info("Cast media disabled (client.video.src=none and client.audio.src=none); "
                    + "tray Cast stays grayed and outbound discovery is skipped");
        }
        return new MirrorCaster(
                airPlayConfig.isMdnsLoopback(),
                cast.videoEnabled(),
                cast.audioEnabled());
    }

    @Bean
    @ConditionalOnProperty(value = "airplay.tray-enabled", havingValue = "true", matchIfMissing = true)
    public SystemTrayMenu systemTrayMenu(
            ApplicationShutdown shutdown,
            MirrorCaster mirrorCaster,
            AirPlayConfig airPlayConfig,
            ObjectProvider<FullscreenController> display) {
        return new SystemTrayMenu(shutdown, mirrorCaster, airPlayConfig.getServerName(), display.getIfAvailable());
    }

    @Bean
    public AirPlayServer airPlayServer(AirPlayConfig airPlayConfig, Playback playback) {
        return new AirPlayServer(airPlayConfig, playback);
    }

    @Bean
    public ApplicationShutdown applicationShutdown(ApplicationContext context) {
        return new ApplicationShutdown(context);
    }

    @Bean
    @ConditionalOnProperty(value = "launcher.control.enabled", havingValue = "true")
    public LocalControlServer localControlServer(
            @Value("${launcher.control.port:0}") int port,
            @Value("${launcher.control.token:}") String token,
            ApplicationShutdown applicationShutdown,
            ObjectProvider<FullscreenController> display) {
        return new LocalControlServer(port, token, applicationShutdown, display.getIfAvailable());
    }
}
