package ru.trkpo.goals.feed.service;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
public class FeedChangeNotifier {

  private static final Logger log = LoggerFactory.getLogger(FeedChangeNotifier.class);
  private static final long STREAM_TIMEOUT_MS = 30 * 60 * 1000L;

  private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();

  public SseEmitter subscribe() {
    var emitter = new SseEmitter(STREAM_TIMEOUT_MS);
    add(emitter);
    return emitter;
  }

  void add(SseEmitter emitter) {
    emitters.add(emitter);
    emitter.onCompletion(() -> emitters.remove(emitter));
    emitter.onTimeout(
        () -> {
          emitters.remove(emitter);
          emitter.complete();
        });
    emitter.onError(exception -> emitters.remove(emitter));
  }

  public void changedAfterCommit() {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      changed();
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            changed();
          }
        });
  }

  void changed() {
    for (SseEmitter emitter : emitters) {
      try {
        emitter.send(
            SseEmitter.event().name("changed").data("{\"event\":\"changed\",\"scope\":\"feed\"}"));
      } catch (IOException | IllegalStateException exception) {
        emitters.remove(emitter);
        emitter.complete();
      }
    }
  }
}
