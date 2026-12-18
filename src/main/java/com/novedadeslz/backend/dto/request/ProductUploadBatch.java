package com.novedadeslz.backend.dto.request;

import java.util.UUID;

/** Lote firmado por la API. El cliente nunca elige los identificadores ni las URLs nuevas. */
public record ProductUploadBatch(UUID id, long timestamp, int imageCount, boolean video, String token) {}
