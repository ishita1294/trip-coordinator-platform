package com.ishita.tripcoordinatorplatform.storage;

import java.io.InputStream;

public interface DocumentStorage {


    String store(
            Long tripId,
            String originalFileName,
            String contentType,
            long contentLength,
            InputStream inputStream
    );

    InputStream open(String storageKey);
}
