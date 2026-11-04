package com.ishita.tripcoordinatorplatform.assistant;

import java.util.concurrent.Executor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Gets Ask AI ready right after the application has started, so the first real question is not slower than the next ones.
 * <p>
 * Why it exists: the first call to OpenAI has to open the network connection, do the secure handshake and load code that
 * later calls reuse. This sends one tiny made-up request ("Hello", no user or trip data) in the background. It never delays
 * start-up or the health check, any failure is only logged and ignored, and it runs only when
 * {@code app.ai.assistant.warmup.enabled=true}, which is on in the deployed settings and absent in tests and the evaluation.
 */
@Component
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name="app.ai.assistant.warmup.enabled",havingValue="true")
public class AssistantWarmup {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(AssistantWarmup.class);
    private final ObjectProvider<AssistantModel> model;
    private final Executor background;

    @Autowired
    public AssistantWarmup(ObjectProvider<AssistantModel> model){
        this(model,task->{var thread=new Thread(task,"ask-ai-warmup");thread.setDaemon(true);thread.start();});
    }
    AssistantWarmup(ObjectProvider<AssistantModel> model,Executor background){this.model=model;this.background=background;}

    /** Starts the warm-up in the background once the application is ready; returns at once. */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady(){background.execute(this::warmUp);}

    /** Sends the one warm-up request and logs the outcome; nothing it does can fail the application. */
    void warmUp(){
        long started=System.nanoTime();
        try {
            var assistant=model.getIfAvailable();
            if(assistant==null){log.info("Ask AI stage=warmup outcome=skipped reason=no_model");return;}
            assistant.warmUp();
            log.info("Ask AI stage=warmup outcome=ok durationMs={}",(System.nanoTime()-started)/1_000_000);
        }catch(Throwable failure){
            // Only the kind of failure is logged: provider messages are never copied into logs.
            log.info("Ask AI stage=warmup outcome=failed reason={} durationMs={}",failure.getClass().getSimpleName(),
                    (System.nanoTime()-started)/1_000_000);
        }
    }
}
