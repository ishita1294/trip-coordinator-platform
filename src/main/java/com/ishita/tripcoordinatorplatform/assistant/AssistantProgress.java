package com.ishita.tripcoordinatorplatform.assistant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Shows which step Ask AI is on. Only a short step name is stored, never the question, answer or booking details.
 * In memory only, so with several server tasks a status request may miss and the screen keeps its generic spinner.
 */
@Component
public class AssistantProgress {
    /** Each stage covers the whole period until the next one starts, since the lookups themselves are far faster than a status check. */
    public enum Stage {
        THINKING("Thinking"), CHECKING("Checking your bookings"), CHECKING_FREE_TIME("Checking your free time"),
        FINDING_PLACES("Finding places for your free time"),
        RETRYING("Taking a little longer than usual");
        private final String text;
        Stage(String text){this.text=text;}
        public String text(){return text;}
    }
    static final Duration LIFETIME=Duration.ofMinutes(5);
    /** A safety limit so abandoned entries can never grow without bound. */
    static final int MAX_ENTRIES=2000;
    private record Entry(Long actor,UUID conversation,Stage stage,Instant updated) {}
    private final Map<UUID,Entry> entries=new ConcurrentHashMap<>();
    private final Clock clock;
    public AssistantProgress(){this(Clock.systemUTC());}
    AssistantProgress(Clock clock){this.clock=clock;}

    public void report(UUID requestId,Long actor,UUID conversation,Stage stage){
        if(requestId==null || actor==null)return;
        Instant now=clock.instant();
        if(entries.size()>=MAX_ENTRIES)entries.values().removeIf(e->expired(e,now));
        if(entries.size()>=MAX_ENTRIES && !entries.containsKey(requestId))return;
        entries.put(requestId,new Entry(actor,conversation,stage,now));
    }

    public Optional<String> read(UUID requestId,Long actor,UUID conversation){
        var entry=requestId==null?null:entries.get(requestId);
        if(entry==null)return Optional.empty();
        if(expired(entry,clock.instant())){entries.remove(requestId,entry);return Optional.empty();}
        if(!entry.actor().equals(actor) || !entry.conversation().equals(conversation))return Optional.empty();
        return Optional.of(entry.stage().text());
    }

    public void finish(UUID requestId){if(requestId!=null)entries.remove(requestId);}

    private static boolean expired(Entry entry,Instant now){return entry.updated().plus(LIFETIME).isBefore(now);}

    // The model client does not know which question it is working on, so the service tells it, on the same thread,
    // what to do if it has to try a call again.
    private static final ThreadLocal<Runnable> RETRY_NOTICE=new ThreadLocal<>();

    public static Handle onModelRetry(Runnable notice){
        RETRY_NOTICE.set(notice);
        return RETRY_NOTICE::remove;
    }

    public interface Handle extends AutoCloseable {
        @Override void close();
    }

    public static void modelRetrying(){
        var notice=RETRY_NOTICE.get();
        if(notice!=null)notice.run();
    }
}
