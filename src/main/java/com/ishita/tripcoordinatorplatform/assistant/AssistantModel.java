package com.ishita.tripcoordinatorplatform.assistant;

import com.openai.models.responses.*;
import java.util.List;

public interface AssistantModel {
    Response respond(List<ResponseInputItem> input,boolean allowTools,boolean everyone);
    default void warmUp(){}
}
