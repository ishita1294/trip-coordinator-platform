package com.ishita.tripcoordinatorplatform.assistant;

import com.openai.models.responses.ResponseCreateParams;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/**
 * A short, content-free "fingerprint" of one model request: a few letters and digits per part of the prompt.
 * <p>
 * Why it exists: OpenAI only reuses ("caches") the front part of a prompt that is identical to an earlier request. When
 * nothing is reused, the cause is almost always that something near the front changed. Logging a fingerprint of the
 * standing instructions, the lookup tools and each input message lets us compare two requests and see exactly how many
 * leading messages stayed the same, without writing any traveller or trip text to the log.
 */
public record AssistantPromptFingerprint(String instructions,String tools,List<String> items,int inputChars) {
    /** Builds the fingerprint of a request that is about to be sent. */
    public static AssistantPromptFingerprint of(ResponseCreateParams params){
        var input=params.input().filter(ResponseCreateParams.Input::isResponse).map(ResponseCreateParams.Input::asResponse).orElse(List.of());
        return new AssistantPromptFingerprint(hash(params.instructions().orElse("")),hash(String.valueOf(params.tools().orElse(List.of()))),
                input.stream().map(item->hash(String.valueOf(item))).toList(),input.stream().mapToInt(item->String.valueOf(item).length()).sum());
    }

    /** How many input messages, counted from the first, are identical to the earlier request's (0 if there was none). */
    public int sharedLeadingItems(AssistantPromptFingerprint earlier){
        if(earlier==null || !instructions.equals(earlier.instructions) || !tools.equals(earlier.tools))return 0;
        int shared=0;
        while(shared<items.size() && shared<earlier.items.size() && items.get(shared).equals(earlier.items.get(shared)))shared++;
        return shared;
    }

    /** One log-friendly line: the part fingerprints, the message count and how much of the front matched the earlier request. */
    public String describe(AssistantPromptFingerprint earlier){
        return "instructions="+instructions+" tools="+tools+" items="+items.size()+" sharedLeadingItems="+sharedLeadingItems(earlier)
                +" sameInstructions="+(earlier!=null && instructions.equals(earlier.instructions))
                +" sameTools="+(earlier!=null && tools.equals(earlier.tools))+" inputChars="+inputChars;
    }

    private static String hash(String text){
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)),0,4);}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
}
