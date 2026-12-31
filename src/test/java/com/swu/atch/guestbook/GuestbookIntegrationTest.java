package com.swu.atch.guestbook;

import com.swu.atch.guestbook.repository.GuestbookEntryRepository;
import com.swu.atch.reward.admin.AdminAccess;
import com.swu.atch.reward.admin.AdminPrincipal;
import com.swu.atch.support.IsolatedAuthIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class GuestbookIntegrationTest extends IsolatedAuthIntegrationTest {
    static final String API = "/api/v1/guestbook";
    static final String ADMIN = "/api/v1/admin/guestbook";
    static final AdminPrincipal OPERATOR = new AdminPrincipal(7L, "test");
    @Autowired MockMvc mvc;
    @Autowired GuestbookInk normalizer;
    @Autowired GuestbookEntryRepository entries;
    @Autowired GuestbookService service;
    @Autowired GuestbookUploadLimit uploads;
    @Autowired StringRedisTemplate redis;
    @MockitoBean GuestbookStorage storage;
    @MockitoBean AdminAccess access;
    private final ConcurrentHashMap<String, byte[]> images = new ConcurrentHashMap<>();

    @BeforeEach void setup() {
        entries.deleteAllInBatch();
        when(access.isCurrent(OPERATOR)).thenReturn(true);
        doAnswer(call -> { images.put(call.getArgument(0), call.getArgument(1)); return null; })
                .when(storage).upload(anyString(), any());
        when(storage.download(anyString())).thenAnswer(call -> images.get((String) call.getArgument(0)));
        doAnswer(call -> { images.remove((String) call.getArgument(0)); return null; })
                .when(storage).delete(anyString());
    }

    private RequestPostProcessor admin() {
        return authentication(new UsernamePasswordAuthenticationToken(OPERATOR, null,
                List.of(new SimpleGrantedAuthority("ROLE_ITEM_ADMIN"))));
    }

    private byte[] ink(int x) throws Exception {
        var image = new BufferedImage(1161, 1039, BufferedImage.TYPE_INT_ARGB);
        if (x > 0) image.setRGB(x, 500, 0xff1f1f21);
        var buffer = new ByteArrayOutputStream();
        ImageIO.write(image, "png", buffer);
        return buffer.toByteArray();
    }

    // 전시 중 저장된 데이터를 서비스에서 준비한다. 공개 HTTP 경로로는 새 글을 쓸 수 없다.
    private long save(UUID browser, UUID id, byte[] image) {
        return service.save(browser, id, image).id();
    }

    @Test void readingIsPublicButOnlyOperatorsCanDeleteAndExport() throws Exception {
        mvc.perform(get("/leaflet/index.html")).andExpect(status().isOk());
        mvc.perform(get("/leaflet/assets/guestbook/bg3.png")).andExpect(status().isOk());
        mvc.perform(get(API)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        long id = save(UUID.randomUUID(), UUID.randomUUID(), ink(500));
        mvc.perform(get(API + "/" + id + "/image")).andExpect(status().isOk());
        mvc.perform(delete(API + "/" + id)).andExpect(status().isUnauthorized());
        mvc.perform(delete(ADMIN + "/" + id).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(delete(ADMIN + "/" + id).with(admin())).andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/export")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/todos")).andExpect(status().isUnauthorized());
        mvc.perform(get(API)).andExpect(jsonPath("$.total").value(1));
        verify(storage, never()).delete(anyString());
        verifyNoInteractions(access);
    }

    @Test void archiveRejectsNewAndRetriedUploadsWithoutChangingExistingNotes() throws Exception {
        UUID browser = UUID.randomUUID();
        UUID saved = UUID.randomUUID();
        byte[] png = ink(520);
        long id = save(browser, saved, png);
        clearInvocations(storage);

        for (UUID request : List.of(saved, UUID.randomUUID())) {
            mvc.perform(post(API).header("X-Guestbook-Browser", browser).contentType("image/png")
                            .header("X-Request-Id", request).content(png))
                    .andExpect(status().isMethodNotAllowed());
        }
        mvc.perform(post(API).with(user("guest")).contentType("image/png").content(png))
                .andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(storage);
        assertThat(entries.count()).isOne();
        mvc.perform(get(API + "/" + id + "/image")).andExpect(status().isOk()).andExpect(content().bytes(png));
    }

    @Test void leafletOriginCanReadButCannotUploadThroughProxy() throws Exception {
        String origin = "https://leaflet.atch.cloud";
        mvc.perform(get(API).header(HttpHeaders.ORIGIN, origin)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin));
        mvc.perform(post(API).header(HttpHeaders.ORIGIN, origin)
                        .header("X-Guestbook-Browser", UUID.randomUUID()).contentType("image/png")
                        .header("X-Request-Id", UUID.randomUUID()).content(ink(500)))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin));
        mvc.perform(get(API).header(HttpHeaders.ORIGIN, "https://other.example"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(storage);
        assertThat(entries.count()).isZero();
    }

    @Test void unsuccessfulTransferCanBeRetriedWithTheSameRequest() throws Exception {
        UUID browser = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var data = ink(550);
        doThrow(GuestbookException.unavailable()).doNothing().when(storage).upload(anyString(), any());
        assertThatThrownBy(() -> save(browser, id, data)).isInstanceOf(GuestbookException.class);
        assertThat(entries.count()).isZero();
        save(browser, id, data);
        for (int i = 0; i < 4; i++) save(browser, UUID.randomUUID(), data);
        assertThat(entries.count()).isEqualTo(5);
    }

    @Test void allowsFiveImmediateSavesAndRejectsOnlyNewUploadsAtCapacity() throws Exception {
        UUID browser = UUID.randomUUID();
        byte[] png = ink(560);
        UUID first = UUID.randomUUID();
        long id = save(browser, first, png);
        for (int i = 1; i < 5; i++) save(browser, UUID.randomUUID(), png);
        assertThat(save(browser, first, png)).isEqualTo(id);
        assertThatThrownBy(() -> save(browser, UUID.randomUUID(), png))
                .isInstanceOfSatisfying(GuestbookUploadLimit.Exceeded.class,
                        ex -> assertThat(ex.retryAfter).isBetween(1L, 60L));
        mvc.perform(get(API)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(5));
        mvc.perform(get(API + "/" + id + "/image")).andExpect(status().isOk());
        verify(storage, times(5)).upload(anyString(), any());
    }

    @Test void onlyOneSlotReopensWhenTheOldestUploadAgesOut() {
        UUID browser = UUID.randomUUID();
        var oldest = uploads.reserve(browser);
        for (int i = 1; i < 5; i++) uploads.reserve(browser);
        assertThatThrownBy(() -> uploads.reserve(browser)).isInstanceOf(GuestbookUploadLimit.Exceeded.class);
        assertThat(redis.getExpire(oldest.key())).isBetween(1L, 60L);
        assertThatCode(() -> uploads.reserve(UUID.randomUUID())).doesNotThrowAnyException();
        redis.opsForZSet().add(oldest.key(), oldest.member(), 0);
        assertThatCode(() -> uploads.reserve(browser)).doesNotThrowAnyException();
        assertThatThrownBy(() -> uploads.reserve(browser)).isInstanceOf(GuestbookUploadLimit.Exceeded.class);
    }

    @Test void concurrentUploadsCannotExceedFive() throws Exception {
        UUID browser = UUID.randomUUID();
        var ready = new CyclicBarrier(10);
        try (var pool = Executors.newFixedThreadPool(10)) {
            var attempts = new java.util.ArrayList<Future<Boolean>>();
            for (int i = 0; i < 10; i++) {
                attempts.add(pool.submit(() -> {
                    ready.await(5, TimeUnit.SECONDS);
                    try {
                        uploads.reserve(browser);
                        return true;
                    } catch (GuestbookUploadLimit.Exceeded ex) {
                        return false;
                    }
                }));
            }
            int accepted = 0;
            for (var attempt : attempts) if (attempt.get(10, TimeUnit.SECONDS)) accepted++;
            assertThat(accepted).isEqualTo(5);
        }
    }

    @Test void concurrentRetriesKeepOneEntryAndOneImage() throws Exception {
        UUID id = UUID.randomUUID();
        var data = ink(560);
        var uploaded = new CyclicBarrier(2);
        doAnswer(call -> {
            images.put(call.getArgument(0), call.getArgument(1));
            uploaded.await(8, TimeUnit.SECONDS);
            return null;
        }).when(storage).upload(anyString(), any());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> service.save(id, id, data));
            var second = executor.submit(() -> service.save(id, id, data));
            assertThat(first.get(15, TimeUnit.SECONDS).id()).isEqualTo(second.get(15, TimeUnit.SECONDS).id());
        }
        assertThat(entries.count()).isEqualTo(1);
        assertThat(images).containsOnlyKeys(entries.findByRequestId(id).orElseThrow().getImageKey());
    }

    @Test void invalidatedOperatorCannotRemovePublicNotes() throws Exception {
        long id = save(UUID.randomUUID(), UUID.randomUUID(), ink(500));
        when(access.isCurrent(OPERATOR)).thenReturn(false);
        mvc.perform(delete(ADMIN + "/" + id).with(admin()).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(get(API)).andExpect(jsonPath("$.total").value(1));
        verify(storage, never()).delete(anyString());
    }

    @Test void replayConflictAndRemoval() throws Exception {
        UUID browser = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        byte[] original = ink(550);
        long id = save(browser, request, original);
        assertThat(save(browser, request, original)).isEqualTo(id);
        verify(storage, times(1)).upload(startsWith("guestbook/"), any());
        assertThatThrownBy(() -> save(browser, request, ink(555)))
                .isInstanceOfSatisfying(GuestbookException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(409));
        mvc.perform(get(API + "/" + id + "/image")).andExpect(status().isOk())
                .andExpect(content().contentType("image/png"));
        mvc.perform(get(API)).andExpect(jsonPath("$.notes[0].id").value(id))
                .andExpect(jsonPath("$.notes[0].imageKey").doesNotExist());
        mvc.perform(delete(ADMIN + "/" + id).with(admin())).andExpect(status().isForbidden());
        mvc.perform(delete(ADMIN + "/" + id).with(admin()).with(csrf())).andExpect(status().isNoContent());
        assertThat(images).isEmpty();
        mvc.perform(get(API + "/" + id + "/image")).andExpect(status().isNotFound());
        assertThatThrownBy(() -> save(browser, request, original))
                .isInstanceOfSatisfying(GuestbookException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(410));
        mvc.perform(get(API)).andExpect(jsonPath("$.total").value(0));
    }

    @Test void acceptsOnlyNonEmptyBoundedInk() throws Exception {
        for (byte[] invalid : List.of(ink(0), new byte[]{1, 2, 3})) {
            assertThatThrownBy(() -> normalizer.normalize(new ByteArrayInputStream(invalid)))
                    .isInstanceOfSatisfying(GuestbookException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(400));
        }
        assertThatThrownBy(() -> normalizer.normalize(new ByteArrayInputStream(new byte[1048577])))
                .isInstanceOfSatisfying(GuestbookException.class, ex -> assertThat(ex.getStatus().value()).isEqualTo(413));
        verifyNoInteractions(storage);
    }

    @Test void galleryPagesAndArchive() throws Exception {
        UUID browser = UUID.randomUUID();
        byte[] png = ink(530);
        for (int i = 0; i < 5; i++) save(browser, UUID.randomUUID(), png);
        UUID another = UUID.randomUUID();
        for (int i = 0; i < 2; i++) save(another, UUID.randomUUID(), png);
        mvc.perform(get(API)).andExpect(jsonPath("$.notes.length()").value(6)).andExpect(jsonPath("$.pages").value(2));
        mvc.perform(get(API + "?page=1")).andExpect(jsonPath("$.notes.length()").value(1));
        var bytes = mvc.perform(get(ADMIN + "/export").with(admin())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (int i = 0; i < 7; i++) {
                assertThat(zip.getNextEntry().getName()).endsWith(".png");
                assertThat(ImageIO.read(new ByteArrayInputStream(zip.readAllBytes())).getWidth()).isEqualTo(1161);
            }
            assertThat(zip.getNextEntry()).isNull();
        }
    }
}
