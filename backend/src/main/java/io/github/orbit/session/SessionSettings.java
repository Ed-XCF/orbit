package io.github.orbit.session;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("orbit")
record SessionSettings(
    @DefaultValue("32") int maxActive,
    @DefaultValue("4") int maxPerUser,
    @DefaultValue("1800") long idleSeconds,
    @DefaultValue("604800") long archiveSeconds) {}
