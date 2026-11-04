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
 * Remembers, for each question being answered, which step Ask AI is on right now ("Thinking", "Checking your bookings"),
 * so the screen can show real progress instead of a generic spinner.
 * <p>
 * Only a short friendly step name is stored: never the question, the answer or any booking detail. Each entry belongs to the
 * user and conversation that asked, so nobody else can read it, and it disappears when the answer is finished or after
 * a few minutes. It lives in this server's memory only, which is enough while a single server task runs the API; with
 * several tasks, a status request could reach a task that does not know the question, and the screen would simply keep
 * its generic spinner.
 */
@Component
public class AssistantProgress {
    /**
     * The steps shown to the user, each with its plain wording. Each one covers the whole period it describes: "Thinking"
     * lasts from the question being sent until the first booking lookup, and "Checking your bookings" lasts from then until
     * the answer is saved, including the model rounds that follow the lookups (the lookups themselves take only a few
     * milliseconds, far less than one status check).
     */
    public enum Stage {
        THINKING("Thinking"), CHECKING("Checking your bookings"), RETRYING("Taking a little longer than usual");
        private final String text;
        Stage(String text){this.text=text;}
        public String text(){return text;}
    }
    /** How long an unfinished entry is kept. */
    static final Duration LIFETIME=Duration.ofMinutes(5);
    /** A safety limit so abandoned entries can never grow without bound. */
    static final int MAX_ENTRIES=2000;
    private record Entry(Long actor,UUID conversation,Stage stage,Instant updated) {}
    private final Map<UUID,Entry> entries=new ConcurrentHashMap<>();
    private final Clock clock;
    public AssistantProgress(){this(Clock.systemUTC());}
    AssistantProgress(Clock clock){this.clock=clock;}

    /** Records the step a question has reached, replacing the previous one. */
    public void report(UUID requestId,Long actor,UUID conversation,Stage stage){
        if(requestId==null || actor==null)return;
        Instant now=clock.instant();
        if(entries.size()>=MAX_ENTRIES)entries.values().removeIf(e->expired(e,now));
        if(entries.size()>=MAX_ENTRIES && !entries.containsKey(requestId))return;
        entries.put(requestId,new Entry(actor,conversation,stage,now));
    }

    /** Returns the step's wording only for the user and conversation that asked, and only while it is still fresh. */
    public Optional<String> read(UUID requestId,Long actor,UUID conversation){
        var entry=requestId==null?null:entries.get(requestId);
        if(entry==null)return Optional.empty();
        if(expired(entry,clock.instant())){entries.remove(requestId,entry);return Optional.empty();}
        if(!entry.actor().equals(actor) || !entry.conversation().equals(conversation))return Optional.empty();
        return Optional.of(entry.stage().text());
    }

    /** Forgets a question once its answer is saved (or has failed). */
    public void finish(UUID requestId){if(requestId!=null)entries.remove(requestId);}

    private static boolean expired(Entry entry,Instant now){return entry.updated().plus(LIFETIME).isBefore(now);}

    // The model client does not know which question it is working on, so the service tells it, on the same thread,
    // what to do if it has to try a call again.
    private static final ThreadLocal<Runnable> RETRY_NOTICE=new ThreadLocal<>();

    /** While the returned handle is open, a model retry on this thread calls {@code notice}. */
    public static Handle onModelRetry(Runnable notice){
        RETRY_NOTICE.set(notice);
        return RETRY_NOTICE::remove;
    }

    /** Closing the handle stops the retry notice; it never throws. */
    public interface Handle extends AutoCloseable {
        @Override void close();
    }

    /** Called by the model client when it is about to try a call again. */
    public static void modelRetrying(){
        var notice=RETRY_NOTICE.get();
        if(notice!=null)notice.run();
    }
}
