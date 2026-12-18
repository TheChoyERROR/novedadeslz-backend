package com.novedadeslz.backend.service;

import com.cloudinary.Api;
import com.cloudinary.Cloudinary;
import com.cloudinary.api.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.novedadeslz.backend.dto.request.ProductRequest;
import com.novedadeslz.backend.dto.request.ProductUploadBatch;
import com.novedadeslz.backend.model.User;
import com.novedadeslz.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:productUpload;MODE=Oracle;DB_CLOSE_ON_EXIT=FALSE",
        "cloudinary.cloud-name=test-cloud", "cloudinary.api-key=fake-key", "cloudinary.api-secret=fake-secret"
})
@AutoConfigureMockMvc
@Transactional
@WithMockUser(username = "admin@example.test", roles = "ADMIN")
class ProductUploadServiceTest {
    @Autowired private ProductUploadService uploads;
    @Autowired private ProductService products;
    @Autowired private UserRepository users;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @MockitoSpyBean private Cloudinary cloudinary;
    @MockitoBean private CloudinaryService storage;
    private final Api api = mock(Api.class);

    @BeforeEach
    void setup() {
        doReturn(api).when(cloudinary).api();
        users.save(User.builder().email("admin@example.test").fullName("Admin test")
                .passwordHash("unused").role(User.Role.ADMIN).build());
    }

    @Test
    @WithMockUser(roles = "USER")
    void onlyAdministratorsCanSign() throws Exception {
        mvc.perform(post("/api/products/upload-signatures?images=2&video=false"))
                .andExpect(status().isForbidden());
    }

    @Test
    void signsOnlyFixedOptionsWithoutReturningSecrets() throws Exception {
        String json = mvc.perform(post("/api/products/upload-signatures?images=20&video=true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.images.length()").value(20))
                .andExpect(jsonPath("$.data.video.overwrite").value("false"))
                .andExpect(jsonPath("$.data.cloudName").value("test-cloud"))
                .andReturn().getResponse().getContentAsString();
        assertThat(json).doesNotContain("fake-secret");
        assertThat(mapper.readTree(json).at("/data/images/0/signature").asText()).isNotBlank();
        assertThatThrownBy(() -> uploads.sign(21, true, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsModifiedBatchesAndSignaturesForOtherProductsBeforeCallingCloudinary() {
        var batch = uploads.sign(1, false, 42L).batch();
        var modified = new ProductUploadBatch(batch.id(), batch.timestamp(), 3, true, batch.token());
        assertThatThrownBy(() -> uploads.resolve(batch, 43L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> uploads.resolve(modified, 42L)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(api);
    }

    @Test
    void acceptsTwentyImagesInTwoPagesWithOnlyTheProductPart() throws Exception {
        var plan = uploads.sign(20, false, null);
        var images = plan.images().stream().map(item -> row(item, "image")).toList();
        doReturn(resources(images.subList(0, 10)), resources(images.subList(10, 20)))
                .when(api).resourcesByIds(any(), any());
        byte[] payload = mapper.writeValueAsBytes(product(plan.batch()));
        assertThat(payload.length).isLessThan(1024);
        mvc.perform(multipart("/api/products").file(
                new MockMultipartFile("product", "", "text/plain", payload)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.imageUrls.length()").value(20))
                .andExpect(jsonPath("$.data.imageUrls[19]").value(images.getLast().get("secure_url")));
        verify(api, times(2)).resourcesByIds(any(), any());
        verifyNoInteractions(storage);
    }

    @Test
    void usesVerifiedUrlsInOriginalOrderAndRejectsDuplicateSaves() throws Exception {
        var plan = uploads.sign(2, true, null);
        var first = row(plan.images().getFirst(), "image");
        var last = row(plan.images().getLast(), "image");
        var video = row(plan.video(), "video");
        doReturn(resources(List.of(last, first)), resources(List.of(video)),
                resources(List.of(first, last)), resources(List.of(video))).when(api).resourcesByIds(any(), any());
        var request = product(plan.batch());
        var created = products.createProduct(request, List.of(), null);
        assertThat(created.getImageUrls()).containsExactly((String) first.get("secure_url"), (String) last.get("secure_url"));
        assertThat(created.getVideoUrl()).isEqualTo(video.get("secure_url"));
        assertThatThrownBy(() -> products.createProduct(request, List.of(), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ya se guardó");
        verifyNoInteractions(storage);
    }

    @Test
    void editPreservesKeptImagesAndRemovesReplacedMedia() throws Exception {
        var plan = uploads.sign(2, true, null);
        var first = row(plan.images().getFirst(), "image");
        var old = row(plan.images().getLast(), "image");
        var video = row(plan.video(), "video");
        doReturn(resources(List.of(first, old)), resources(List.of(video))).when(api).resourcesByIds(any(), any());
        var created = products.createProduct(product(plan.batch()), List.of(), null);

        var extra = uploads.sign(1, false, created.getId());
        var photo = row(extra.images().getFirst(), "image");
        var response = resources(List.of(photo));
        when(api.resourcesByIds(any(), any())).thenReturn(response);
        var request = product(extra.batch());
        request.setImageUrls(List.of(created.getImageUrls().getFirst()));
        request.setRemoveVideo(true);
        when(storage.deleteMedia(any())).thenReturn(true);

        var updated = products.updateProduct(created.getId(), request, List.of(), null);
        assertThat(updated.getImageUrls()).containsExactly((String) first.get("secure_url"), (String) photo.get("secure_url"));
        assertThat(updated.getVideoUrl()).isNull();
        verify(storage).deleteMedia((String) old.get("secure_url"));
        verify(storage).deleteMedia((String) video.get("secure_url"));
        verifyNoMoreInteractions(storage);
    }

    @Test
    void rejectsForeignUrlsInvalidTypesAndExcessSize() throws Exception {
        var plan = uploads.sign(1, false, null);
        var image = row(plan.images().getFirst(), "image");
        var response = resources(List.of(image));
        when(api.resourcesByIds(any(), any())).thenReturn(response);
        for (var invalid : Map.<String, Object>of("secure_url", "https://example.test/file",
                "resource_type", "video", "bytes", 5242881, "public_id", "other", "format", "svg").entrySet()) {
            Object old = image.put(invalid.getKey(), invalid.getValue());
            assertThatThrownBy(() -> uploads.resolve(plan.batch(), null)).isInstanceOf(IllegalArgumentException.class);
            image.put(invalid.getKey(), old);
        }
    }

    private static ProductRequest product(ProductUploadBatch batch) {
        var request = new ProductRequest();
        request.setName("Bolso");
        request.setPrice(BigDecimal.TEN);
        request.setCategory("Accesorios");
        request.setStock(4);
        request.setUploadBatch(batch);
        return request;
    }

    private static Map<String, Object> row(Map<String, Object> signed, String kind) {
        String format = kind.equals("video") ? "mp4" : "jpg";
        String id = signed.get("public_id").toString();
        return new HashMap<>(Map.of("public_id", id, "resource_type", kind, "format", format,
                "version", 100, "bytes", kind.equals("video") ? 52428800 : 5242880, "type", "upload",
                "secure_url", "https://res.cloudinary.com/test-cloud/" + kind + "/upload/v100/" + id + "." + format));
    }

    private static ApiResponse resources(List<Map<String, Object>> rows) {
        var response = mock(ApiResponse.class);
        when(response.get("resources")).thenReturn(rows);
        return response;
    }
}
