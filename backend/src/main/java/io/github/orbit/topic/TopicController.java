package io.github.orbit.topic;

import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequestMapping("/admin/topics/{topic}")
@RequiredArgsConstructor
class TopicController {
  private static final String TOPIC = "[A-Za-z0-9_-]{1,128}";
  private final ServiceCredentials access;
  private final TopicAdministration service;

  @ModelAttribute
  void admin(HttpServletRequest request) {
    access.authenticate(request, ServiceCredentials.Caller.ADMIN);
  }

  @PostMapping("/releases")
  @ResponseStatus(HttpStatus.CREATED)
  void create(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicAdministration.Release release) {
    service.create(topic, release);
  }

  @PostMapping("/active")
  void activate(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicAdministration.Activation activation) {
    service.activate(topic, activation);
  }

  @PostMapping("/members")
  void membership(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicAdministration.Membership membership) {
    service.membership(topic, membership);
  }
}
