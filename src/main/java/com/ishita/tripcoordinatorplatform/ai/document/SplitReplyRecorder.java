package com.ishita.tripcoordinatorplatform.ai.document;

public interface SplitReplyRecorder {
    SplitReplyRecorder NONE = (target, responseId, status, rawReply) -> { };

    /** Must not throw into extraction; callers also guard against it. The reply may contain document text. */
    void record(SplitCallTarget target, String responseId, String status, String rawReply);
}
