package com.ishita.tripcoordinatorplatform.assistant;

import com.openai.models.responses.*;
import java.util.List;

/** Requests one model response. Tests can supply responses without calling OpenAI. */
public interface AssistantModel {
    Response respond(List<ResponseInputItem> input,boolean allowTools);
    /**
     * Sends one small, harmless request so the first real question does not pay for opening the connection and loading code.
     * Models that need no warm-up do nothing.
     */
    default void warmUp(){}
}
