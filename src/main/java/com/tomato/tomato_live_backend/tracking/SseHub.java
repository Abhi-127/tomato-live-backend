package com.tomato.tomato_live_backend.tracking;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class SseHub {

    private static class EmitterList extends CopyOnWriteArrayList<SseEmitter> {}

    private final ConcurrentHashMap<String, EmitterList> channels = new ConcurrentHashMap<>();

    public SseEmitter register(String orderId) {
        SseEmitter emitter = new SseEmitter(0L);
        EmitterList list = channels.computeIfAbsent(orderId, k -> new EmitterList());
        list.add(emitter);

        Runnable cleanup = () -> remove(orderId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        return emitter;
    }

    public void publish(String orderId, String eventName, String jsonPayload) {
        EmitterList list = channels.get(orderId);
        if (list == null || list.isEmpty()) return;

        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(jsonPayload));
            } catch (IOException | IllegalStateException ex) {
                remove(orderId, emitter);
            }
        }
    }

    private void remove(String orderId, SseEmitter emitter) {
        EmitterList list = channels.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                channels.remove(orderId, list);
            }
        }
    }
}