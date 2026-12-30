/** 会话、沙箱绑定、连接授权和任务查询。 */
@ApplicationModule(allowedDependencies = {"audit", "topic", "guardrail", "sandbox"})
package io.github.orbit.session;

import org.springframework.modulith.ApplicationModule;
