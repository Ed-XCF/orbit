/** 会话、Run、绑定记录、事件交付与同事务审计。 */
@ApplicationModule(allowedDependencies = {"audit", "topic", "guardrail", "sandbox"})
package io.github.orbit.session;

import org.springframework.modulith.ApplicationModule;
