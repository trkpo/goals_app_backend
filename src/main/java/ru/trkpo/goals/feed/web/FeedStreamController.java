package ru.trkpo.goals.feed.web;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.trkpo.goals.feed.service.FeedChangeNotifier;

@RestController
@RequestMapping("/api/v1/feed")
class FeedStreamController {

  private final FeedChangeNotifier notifier;

  FeedStreamController(FeedChangeNotifier notifier) {
    this.notifier = notifier;
  }

  @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter stream() {
    return notifier.subscribe();
  }
}
