package com.novedadeslz.backend.service;

import com.cloudinary.Cloudinary;
import com.novedadeslz.backend.dto.request.ProductUploadBatch;
import com.novedadeslz.backend.model.User;
import com.novedadeslz.backend.repository.ProductRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * Fotos y videos viajan del navegador a Cloudinary. La API firma opciones fijas y vuelve
 * a consultar los metadatos con sus propias credenciales antes de vincular el lote.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProductUploadService {
    private final Cloudinary cloudinary;
    private final ProductRepository products;
    private final EntityManager entityManager;

    public record UploadPlan(String cloudName, String apiKey, ProductUploadBatch batch,
                             List<Map<String, Object>> images, Map<String, Object> video) {}
    record Media(List<String> images, String video) {}

    private enum Kind {
        IMAGE("image", List.of("jpg", "jpeg", "png", "webp", "gif"), 5),
        VIDEO("video", List.of("mp4", "mov", "webm"), 50);

        final String type;
        final List<String> formats;
        final long maxBytes;

        Kind(String type, List<String> formats, long maxMiB) {
            this.type = type;
            this.formats = formats;
            this.maxBytes = maxMiB * 1024 * 1024;
        }
    }

    public UploadPlan sign(int imageCount, boolean video, Long productId) {
        checkConfiguration();
        if (imageCount < 0 || imageCount > ProductService.MAX_PRODUCT_IMAGES
                || (imageCount == 0 && (!video || productId == null))) {
            throw new IllegalArgumentException("Cantidad de imágenes inválida para el producto");
        }
        long timestamp = Instant.now().getEpochSecond();
        UUID id = UUID.randomUUID();
        String token = signBatch(id, timestamp, imageCount, video, productId);
        ProductUploadBatch batch = new ProductUploadBatch(id, timestamp, imageCount, video, token);
        return new UploadPlan(cloudinary.config.cloudName, cloudinary.config.apiKey, batch,
                imageIds(batch).stream().map(key -> signUpload(key, Kind.IMAGE, timestamp)).toList(),
                video ? signUpload(videoId(batch), Kind.VIDEO, timestamp) : null);
    }

    private Map<String, Object> signUpload(String key, Kind kind, long timestamp) {
        Map<String, Object> params = new HashMap<>();
        params.put("public_id", key);
        params.put("timestamp", timestamp);
        params.put("allowed_formats", String.join(",", kind.formats));
        params.put("overwrite", "false");
        params.put("signature", cloudinary.apiSignRequest(params, cloudinary.config.apiSecret));
        return params;
    }

    // La firma de Cloudinary no incluye ni el usuario de la tienda ni el producto de destino.
    private String signBatch(UUID id, long timestamp, int count, boolean video, Long productId) {
        String value = "lz-product-v1|" + id + "|" + timestamp + "|" + count + "|" + video
                + "|" + productId + "|" + username();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(cloudinary.config.apiSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("No se pudo firmar el lote de archivos", e);
        }
    }

    private static String username() {
        return SecurityContextHolder.getContext().getAuthentication().getName();
    }

    private void checkConfiguration() {
        if (!StringUtils.hasText(cloudinary.config.cloudName) || !StringUtils.hasText(cloudinary.config.apiKey)
                || !StringUtils.hasText(cloudinary.config.apiSecret)) {
            throw new IllegalArgumentException("Configura Cloudinary para habilitar las subidas directas");
        }
    }

    private List<String> imageIds(ProductUploadBatch batch) {
        return IntStream.range(0, batch.imageCount())
                .mapToObj(index -> "novedadeslz/products/" + batch.id() + "-" + index)
                .toList();
    }

    private String videoId(ProductUploadBatch batch) {
        return "novedadeslz/products/videos/" + batch.id();
    }

    /** Se ejecuta dentro de la transacción de creación o edición de ProductService. */
    Media resolve(ProductUploadBatch batch, Long productId) {
        checkConfiguration();
        long now = Instant.now().getEpochSecond();
        if (batch.id() == null || batch.timestamp() < now - 3600 || batch.timestamp() > now + 60
                || batch.token() == null || batch.token().length() != 64
                || !MessageDigest.isEqual(batch.token().getBytes(StandardCharsets.US_ASCII),
                    signBatch(batch.id(), batch.timestamp(), batch.imageCount(), batch.video(), productId)
                        .getBytes(StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("El lote de archivos es inválido o ha caducado");
        }

        List<String> images = verifyResources(imageIds(batch), Kind.IMAGE);
        String video = batch.video() ? verifyResources(List.of(videoId(batch)), Kind.VIDEO).getFirst() : null;

        // Serializamos la vinculación por administrador para que un reintento concurrente
        // no deje dos productos apuntando a archivos que se borran al editar uno de ellos.
        entityManager.createQuery("select u from User u where u.email = :email", User.class)
                .setParameter("email", username()).setLockMode(LockModeType.PESSIMISTIC_WRITE).getSingleResult();
        String batchId = batch.id().toString();
        if (products.existsByImageUrlContainingOrVideoUrlContaining(batchId, batchId)) {
            throw new IllegalArgumentException("Este lote de archivos ya se guardó");
        }
        return new Media(images, video);
    }

    // El SDK de este proyecto no transmite max_results con resourcesByIds. Limitamos
    // cada página a los diez resultados predeterminados y conservamos el orden local.
    private List<String> verifyResources(List<String> ids, Kind kind) {
        List<String> urls = new ArrayList<>();
        for (int start = 0; start < ids.size(); start += 10) {
            urls.addAll(verifyPage(ids.subList(start, Math.min(start + 10, ids.size())), kind));
        }
        return urls;
    }

    private List<String> verifyPage(List<String> ids, Kind kind) {
        Object resources;
        try {
            resources = cloudinary.api().resourcesByIds(ids, Map.of(
                    "resource_type", kind.type, "type", "upload", "timeout", 8000, "connect_timeout", 4000)).get("resources");
        } catch (Exception e) {
            log.warn("Falló la verificación de archivos de Cloudinary ({})", e.getClass().getSimpleName());
            throw new IllegalArgumentException("No se pudieron verificar los archivos en Cloudinary");
        }
        if (!(resources instanceof List<?> rows) || rows.size() != ids.size()) {
            throw new IllegalArgumentException("Faltan archivos del producto en Cloudinary");
        }

        Map<String, String> urls = new HashMap<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> item)
                    || !(item.get("public_id") instanceof String id) || !ids.contains(id)
                    || !kind.type.equals(item.get("resource_type")) || !"upload".equals(item.get("type"))
                    || !(item.get("bytes") instanceof Number bytes)
                    || bytes.longValue() <= 0 || bytes.longValue() > kind.maxBytes
                    || !(item.get("format") instanceof String format) || !kind.formats.contains(format)
                    || !(item.get("version") instanceof Number version) || version.longValue() <= 0) {
                throw new IllegalArgumentException("Tipo, tamaño o identificador de archivo inválido");
            }
            String url = "https://res.cloudinary.com/" + cloudinary.config.cloudName + "/" + kind.type
                    + "/upload/v" + version.longValue() + "/" + id + "." + format;
            if (!url.equals(item.get("secure_url")) || urls.put(id, url) != null) {
                throw new IllegalArgumentException("URL de archivo inválida o repetida");
            }
        }
        return ids.stream().map(urls::get).toList();
    }
}
