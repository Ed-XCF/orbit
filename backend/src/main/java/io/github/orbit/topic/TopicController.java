package io.github.orbit.topic;

import io.github.orbit.ServiceCredentials;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequestMapping("/admin/topics")
@RequiredArgsConstructor
class TopicController {
  private static final String TOPIC = "[A-Za-z0-9_-]{1,128}";
  private final ServiceCredentials access;
  private final TopicAdministration service;
  private final TopicCatalog catalog;

  @GetMapping
  TopicCatalog.Listing list() {
    return catalog.list();
  }

  @GetMapping("/{topic}")
  TopicCatalog.View read(@PathVariable @Pattern(regexp = TOPIC) String topic) {
    return catalog.read(topic);
  }

  @GetMapping("/{topic}/releases/{version}")
  TopicCatalog.Configuration release(
      @PathVariable @Pattern(regexp = TOPIC) String topic, @PathVariable @Positive long version) {
    return catalog.release(topic, version);
  }

  @ModelAttribute
  void admin(HttpServletRequest request) {
    access.authenticate(request, ServiceCredentials.Caller.ADMIN);
  }

  @PostMapping("/{topic}/draft")
  void save(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicCatalog.Draft change) {
    catalog.save(topic, change);
  }

  @PostMapping("/{topic}/discard")
  void discard(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicCatalog.Revision draft) {
    service.discard(topic, draft.revision());
  }

  @PostMapping("/{topic}/publish")
  void publish(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicCatalog.Publication publication) {
    catalog.publish(topic, publication);
  }

  @PostMapping("/{topic}/releases")
  @ResponseStatus(HttpStatus.CREATED)
  void create(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicAdministration.Release release) {
    service.create(topic, release);
  }

  @PostMapping("/{topic}/active")
  void activate(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicAdministration.Activation activation) {
    service.activate(topic, activation);
  }

  @PostMapping("/{topic}/members")
  void membership(
      @PathVariable @Pattern(regexp = TOPIC) String topic,
      @Valid @RequestBody TopicAdministration.Membership membership) {
    service.membership(topic, membership);
  }
}
