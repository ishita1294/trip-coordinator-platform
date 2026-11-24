package com.ishita.tripcoordinatorplatform.intelligence.places;

import java.util.List;

/** Diagnostic log only; with nobody listening, reporting does nothing. */
public final class TextSearchTrace {
    private TextSearchTrace() {}

    public interface Sink {
        void result(String id, String primaryType, List<String> types, String droppedAtProvider);
    }

    private static final ThreadLocal<Sink> CURRENT = new ThreadLocal<>();

    public static void begin(Sink sink) {
        CURRENT.set(sink);
    }

    public static void end() {
        CURRENT.remove();
    }

    public static void report(String id, String primaryType, List<String> types, String droppedAtProvider) {
        Sink sink = CURRENT.get();
        if (sink != null) sink.result(id, primaryType, types, droppedAtProvider);
    }
}
