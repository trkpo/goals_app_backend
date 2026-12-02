package ru.trkpo.goals.feed.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class FeedChangeNotifierTests {

  @Test
  void sendsChangedEventToAllSubscribers() throws IOException {
    var notifier = new FeedChangeNotifier();
    var first = mock(SseEmitter.class);
    var second = mock(SseEmitter.class);
    notifier.add(first);
    notifier.add(second);

    notifier.changed();

    verify(first).send(any(SseEmitter.SseEventBuilder.class));
    verify(second).send(any(SseEmitter.SseEventBuilder.class));
  }

  @Test
  void removesEmitterWhenSendingFails() throws IOException {
    var notifier = new FeedChangeNotifier();
    var good = mock(SseEmitter.class);
    var broken = mock(SseEmitter.class);
    doThrow(new IOException("client disconnected"))
        .when(broken)
        .send(any(SseEmitter.SseEventBuilder.class));
    notifier.add(good);
    notifier.add(broken);

    notifier.changed();
    notifier.changed();

    verify(good, times(2)).send(any(SseEmitter.SseEventBuilder.class));
    verify(broken, times(1)).send(any(SseEmitter.SseEventBuilder.class));
    verify(broken).complete();
  }
}
