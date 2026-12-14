package com.swu.atch.reward;

import com.swu.atch.auth.domain.AuthAccount;
import com.swu.atch.auth.jwt.JwtTokenService;
import com.swu.atch.auth.repository.AuthAccountRepository;
import com.swu.atch.auth.service.AccountCredentials;
import com.swu.atch.reward.admin.*;
import com.swu.atch.reward.asset.CharacterAssetStorage;
import com.swu.atch.reward.domain.*;
import com.swu.atch.reward.repository.*;
import com.swu.atch.support.IsolatedAuthIntegrationTest;
import com.swu.atch.user.domain.User;
import com.swu.atch.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockPart;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

// 커밋 후 이미지 정리와 다른 스레드의 잠금을 검증하므로 테스트 전체를 트랜잭션으로 감싸지 않는다.
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@TestPropertySource(properties = "springdoc.api-docs.enabled=true")
class ItemAdminManagementIntegrationTest extends IsolatedAuthIntegrationTest {
    @MockitoBean AdminProperties admins;
    @MockitoBean CharacterAssetStorage storage;
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired UserRepository users;
    @Autowired AuthAccountRepository accounts;
    @Autowired CharacterItemRepository items;
    @Autowired UserCharacterItemRepository owned;
    @Autowired UserEquippedItemRepository equipped;
    @Autowired RewardGrantRepository grants;
    @Autowired RewardSettlementRepository settlements;
    @Autowired AccountCredentials credentials;
    @Autowired JwtTokenService jwt;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired AdminItemPersistenceService persistence;

    private final Set<Long> allowed = ConcurrentHashMap.newKeySet();
    private final List<Actor> actors = new ArrayList<>();
    private final Set<Long> itemIds = new LinkedHashSet<>();
    private record Actor(User user, AuthAccount account, String email) { }

    @BeforeEach
    void configureOperators() {
        when(admins.enabled()).thenReturn(true);
        when(admins.allows(any())).thenAnswer(invocation -> allowed.contains(invocation.getArgument(0)));
    }

    @AfterEach
    void removeCommittedFixtures() {
        for (var actor : actors) {
            for (String table : List.of("user_equipped_items", "reward_grants", "user_character_items", "reward_settlements")) {
                jdbc.update("delete from " + table + " where user_id=?", actor.user().getId());
            }
        }
        items.deleteAllById(itemIds);
        accounts.deleteAllById(actors.stream().map(actor -> actor.account().getId()).toList());
        users.deleteAllById(actors.stream().map(actor -> actor.user().getId()).toList());
    }

    @Test
    void changesUnusedGradeWithoutChangingImageAndRejectsOldRegistrationReplay() throws Exception {
        var session = login(actor(true));
        var item = item(ItemGrade.A);
        var originalKey = item.getAssetKey();
        var result = call(session, patch(path(item) + "/grade"), "{\"grade\":\"B\"}", 200);
        assertThat(result.at("/item/grade").asText()).isEqualTo("B");
        assertThat(result.at("/item/assetKey").asText()).isEqualTo(originalKey);
        assertThat(result.at("/item/assetUrl").asText()).isEqualTo("https://assets.atch.cloud/" + originalKey);
        assertThat(result.path("gradeEditable").asBoolean()).isTrue();
        assertThat(items.findById(item.getId()).orElseThrow().getGrade()).isEqualTo(ItemGrade.B);
        var before = items.findById(item.getId()).orElseThrow().getUpdatedAt();
        call(session, patch(path(item) + "/grade"), "{\"grade\":\"B\"}", 200);
        assertThat(items.findById(item.getId()).orElseThrow().getUpdatedAt()).isEqualTo(before);
        // 수정 전의 등록 요청은 수정 결과를 덮어쓰지 않는다.
        var request = new AdminItemBatchRequest.Item(item.getItemCode(), item.getName(), ItemGrade.A, item.getCategory(), 0);
        var metadata = new org.springframework.mock.web.MockMultipartFile("metadata", "metadata.json", "application/json",
                json.writeValueAsBytes(new AdminItemBatchRequest(List.of(request))));
        var response = mvc.perform(multipart("/api/v1/admin/character-items/batch").session(session).with(csrf()).file(metadata)
                .file(new org.springframework.mock.web.MockMultipartFile("files", "hat.png", "image/png", imageBytes())))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(body(response).path("code").asText()).isEqualTo("ITEM_CODE_CONFLICT");
        verifyNoInteractions(storage);
    }

    @Test
    void listAllowsEditingButBlocksDeletionForEitherOwnershipOrGrantHistory() throws Exception {
        var session = login(actor(true));
        var owner = actor(false);
        var unused = item(ItemGrade.A);
        var ownedItem = item(ItemGrade.A);
        var grantedItem = item(ItemGrade.A);
        owned.saveAndFlush(UserCharacterItem.acquire(owner.user(), ownedItem));
        grant(owner, grantedItem, false);
        var list = call(session, get("/api/v1/admin/character-items"), null, 200);
        assertThat(entry(list, unused).path("gradeEditable").asBoolean()).isTrue();
        for (var used : List.of(ownedItem, grantedItem)) {
            assertThat(entry(list, used).path("gradeEditable").asBoolean()).isTrue();
            assertThat(entry(list, used).path("deletable").asBoolean()).isFalse();
            assertThat(entry(list, used).path("modificationBlockedReason").asText()).contains("보유", "지급 중지");
            assertThat(call(session, delete(path(used)), null, 409).path("code").asText()).isEqualTo("ITEM_IN_USE");
            assertThat(items.findById(used.getId()).orElseThrow().getGrade()).isEqualTo(ItemGrade.A);
        }
        verifyNoInteractions(storage);
    }

    @Test
    void checksAgainWhenAnItemWasGrantedAfterTheCatalogWasRead() throws Exception {
        var session = login(actor(true));
        var owner = actor(false);
        var item = item(ItemGrade.A);
        assertThat(entry(call(session, get("/api/v1/admin/character-items"), null, 200), item).path("deletable").asBoolean()).isTrue();
        grant(owner, item, true);
        call(session, delete(path(item)), null, 409);
        assertThat(grants.findAllByUser_IdAndRewardDateOrderByRewardGradeAsc(owner.user().getId(), yesterday())).hasSize(1);
        verifyNoInteractions(storage);
    }

    @Test
    void editsOwnedItemWhilePreservingEquipmentAndTheOriginalRewardGrade() throws Exception {
        var session = login(actor(true));
        var owner = actor(false);
        var nextOwner = actor(false);
        var item = item(ItemGrade.A);
        grant(owner, item, true);
        var slot = equipped.saveAndFlush(UserEquippedItem.equip(owner.user(), item, Instant.now()));

        var renamed = call(session, patch(path(item) + "/name"), "{\"name\":\"  새 요리사 모자  \"}", 200);
        assertThat(renamed.at("/item/name").asText()).isEqualTo("새 요리사 모자");
        assertThat(renamed.at("/item/grade").asText()).isEqualTo("A");
        assertThat(renamed.at("/item/assetKey").asText()).isEqualTo(item.getAssetKey());
        var regraded = call(session, patch(path(item) + "/grade"), "{\"grade\":\"S\"}", 200);
        assertThat(regraded.at("/item/name").asText()).isEqualTo("새 요리사 모자");
        assertThat(regraded.at("/item/grade").asText()).isEqualTo("S");

        var replacement = imageFile(0xff43a549);
        var edited = call(session, imageReplacement(item, replacement), null, 200);
        String newKey = edited.at("/item/assetKey").asText();
        String newUrl = edited.at("/item/assetUrl").asText();
        assertThat(newKey).startsWith("item/accessory/catalog-" + item.getId() + "/").isNotEqualTo(item.getAssetKey());
        assertThat(newUrl).isEqualTo("https://assets.atch.cloud/" + newKey);
        assertThat(edited.at("/item/id").asLong()).isEqualTo(item.getId());
        assertThat(edited.at("/item/grade").asText()).isEqualTo("S");
        assertThat(edited.at("/item/name").asText()).isEqualTo("새 요리사 모자");
        var saved = items.findById(item.getId()).orElseThrow();
        assertThat(saved.getItemCode()).isEqualTo(item.getItemCode());
        assertThat(saved.getAssetSha256()).isEqualTo(HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(replacement.getBytes())));
        assertThat(saved.isActive()).isTrue();
        verify(storage).put(eq(newKey), aryEq(replacement.getBytes()), eq("image/png"));
        verify(storage, never()).delete(anyString());

        var appItem = appGet(owner, "/api/v1/character/items/" + item.getId());
        assertThat(appItem.path("assetUrl").asText()).isEqualTo(newUrl);
        assertThat(appItem.path("grade").asText()).isEqualTo("S");
        var ownedPage = appGet(owner, "/api/v1/character/items?grade=S");
        assertThat(ownedPage.path("items").get(0).at("/item/assetUrl").asText()).isEqualTo(newUrl);
        var equippedItem = appGet(owner, "/api/v1/character").at("/slots/3/item");
        assertThat(equippedItem.path("id").asLong()).isEqualTo(item.getId());
        assertThat(equippedItem.path("assetUrl").asText()).isEqualTo(newUrl);
        assertThat(equipped.findById(slot.getId())).isPresent();
        var pastGrant = appGet(owner, "/api/v1/rewards/settlements/" + yesterday()).path("grants").get(0);
        assertThat(pastGrant.path("rewardGrade").asText()).isEqualTo("A");
        assertThat(pastGrant.at("/item/grade").asText()).isEqualTo("S");
        assertThat(pastGrant.at("/item/assetUrl").asText()).isEqualTo(newUrl);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertThat(items.findActiveUnownedForGrant(nextOwner.user().getId(), ItemGrade.A)).isEmpty();
            assertThat(items.findActiveUnownedForGrant(nextOwner.user().getId(), ItemGrade.S))
                    .extracting(CharacterItem::getId).containsExactly(item.getId());
            assertThat(items.findActiveUnownedForGrant(owner.user().getId(), ItemGrade.S)).isEmpty();
        });
        grant(nextOwner, item, true);
        assertThat(appGet(nextOwner, "/api/v1/rewards/settlements/" + yesterday())
                .at("/grants/0/rewardGrade").asText()).isEqualTo("S");
        assertThat(call(session, delete(path(item)), null, 409).path("code").asText()).isEqualTo("ITEM_IN_USE");
    }

    @Test
    void replacesALegacyImageWithoutCreatingARegistrationCode() throws Exception {
        var session = login(actor(true));
        var item = items.saveAndFlush(CharacterItem.builder().name("이전 모자").grade(ItemGrade.A)
                .category(ItemCategory.ACCESSORY).assetKey("캐릭터-모자").build());
        itemIds.add(item.getId());
        var result = call(session, imageReplacement(item, imageFile(0xff2484bc)), null, 200);
        var stored = items.findById(item.getId()).orElseThrow();
        assertThat(stored.getItemCode()).isNull();
        assertThat(stored.getAssetSha256()).hasSize(64);
        assertThat(result.at("/item/assetUrl").asText()).isEqualTo("https://assets.atch.cloud/" + stored.getAssetKey());
        verify(storage, never()).delete(anyString());

        assertThat(call(session, delete(path(item)), null, 200).path("imageCleanupStatus").asText()).isEqualTo("DELETED");
        verify(storage).delete(stored.getAssetKey());
        verify(storage, never()).delete(item.getAssetKey());
    }

    @Test
    void keepsTheOldImageWhenUploadingItsReplacementFails() throws Exception {
        var session = login(actor(true));
        var item = item(ItemGrade.A);
        doThrow(new IllegalStateException("test storage failure")).when(storage).put(anyString(), any(), anyString());
        var result = call(session, imageReplacement(item, imageFile(0xffab5c25)), null, 503);
        assertThat(result.path("code").asText()).isEqualTo("ITEM_IMAGE_UPLOAD_UNAVAILABLE");
        assertThat(items.findById(item.getId()).orElseThrow().getAssetKey()).isEqualTo(item.getAssetKey());
        var attemptedKey = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(storage).put(attemptedKey.capture(), any(), eq("image/png"));
        verify(storage).delete(attemptedKey.getValue());
        verify(storage, never()).delete(item.getAssetKey());
    }

    @Test
    void protectsTheImageAnotherOperatorSavedDuringUpload() throws Exception {
        var session = login(actor(true));
        var other = actor(true);
        var item = item(ItemGrade.A);
        var winningKey = "item/accessory/catalog-" + item.getId() + "/winning-image.png";
        doAnswer(upload -> {
            persistence.replaceImage(new AdminPrincipal(other.user().getId(), credentials.stamp(other.account())),
                    item.getId(), item.getAssetKey(), winningKey, "c".repeat(64));
            return null;
        }).when(storage).put(anyString(), any(), anyString());

        var image = imageFile(0xffdb8c21);
        var conflict = call(session, imageReplacement(item, image), null, 409);
        assertThat(conflict.path("code").asText()).isEqualTo("ITEM_IMAGE_CHANGED");
        assertThat(items.findById(item.getId()).orElseThrow().getAssetKey()).isEqualTo(winningKey);
        call(session, imageReplacement(item, image), null, 409);
        var attemptedKey = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(storage).put(attemptedKey.capture(), any(), eq("image/png"));
        verify(storage).delete(attemptedKey.getValue());
        verify(storage, never()).delete(item.getAssetKey());
        verify(storage, never()).delete(winningKey);
    }

    @Test
    void stopsAndResumesGrantingWithoutRemovingOwnershipEquipmentOrGrantHistory() throws Exception {
        var session = login(actor(true));
        var owner = actor(false);
        var stranger = actor(false);
        var item = item(ItemGrade.A);
        grant(owner, item, true);
        equipped.saveAndFlush(UserEquippedItem.equip(owner.user(), item, Instant.now()));
        var result = call(session, patch(path(item) + "/active"), "{\"active\":false}", 200);
        assertThat(result.at("/item/active").asBoolean()).isFalse();
        assertThat(result.path("deletable").asBoolean()).isFalse();
        var before = items.findById(item.getId()).orElseThrow().getUpdatedAt();
        call(session, patch(path(item) + "/active"), "{\"active\":false}", 200);
        assertThat(items.findById(item.getId()).orElseThrow().getUpdatedAt()).isEqualTo(before);
        assertThat(mvc.perform(get("/api/v1/character/items/" + item.getId()).header("Authorization", bearer(stranger)))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/api/v1/character/items/" + item.getId()).header("Authorization", bearer(owner)))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(owned.existsByUser_IdAndCharacterItem_Id(owner.user().getId(), item.getId())).isTrue();
        assertThat(equipped.findAll().stream().anyMatch(slot -> slot.getCharacterItem().getId().equals(item.getId()))).isTrue();
        assertThat(grants.findAllByUser_IdAndRewardDateOrderByRewardGradeAsc(owner.user().getId(), yesterday()).getFirst().getRewardGrade()).isEqualTo(ItemGrade.A);
        Boolean candidateExists = new TransactionTemplate(transactions).execute(status -> items.findActiveUnownedForGrant(stranger.user().getId(), ItemGrade.A)
                .stream().anyMatch(candidate -> candidate.getId().equals(item.getId())));
        assertThat(candidateExists).isFalse();
        call(session, patch(path(item) + "/active"), "{\"active\":true}", 200);
        assertThat(mvc.perform(get("/api/v1/character/items/" + item.getId()).header("Authorization", bearer(stranger)))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        verifyNoInteractions(storage);
    }

    @Test
    void deletesTheDatabaseRowBeforeRemovingTheUploadedImage() throws Exception {
        var session = login(actor(true));
        var item = item(ItemGrade.A);
        doAnswer(invocation -> {
            assertThat(items.existsById(item.getId())).isFalse();
            return null;
        }).when(storage).delete(item.getAssetKey());
        var result = call(session, delete(path(item)), null, 200);
        assertThat(result.path("deleted").asBoolean()).isTrue();
        assertThat(result.path("imageCleanupStatus").asText()).isEqualTo("DELETED");
        verify(storage).delete(item.getAssetKey());
        call(session, delete(path(item)), null, 404);
        verifyNoMoreInteractions(storage);
    }

    @Test
    void reportsImageCleanupFailureSeparatelyFromSuccessfulDatabaseDeletion() throws Exception {
        var session = login(actor(true));
        var item = item(ItemGrade.A);
        doThrow(new IllegalStateException("S3 unavailable")).when(storage).delete(item.getAssetKey());
        var result = call(session, delete(path(item)), null, 200);
        assertThat(result.path("deleted").asBoolean()).isTrue();
        assertThat(result.path("imageCleanupStatus").asText()).isEqualTo("PENDING");
        assertThat(result.path("message").asText()).contains("별도 정리");
        assertThat(items.existsById(item.getId())).isFalse();
    }

    @Test
    void preservesAnImageThatAnotherItemStillUses() throws Exception {
        var session = login(actor(true));
        var item = item(ItemGrade.A);
        var shared = items.saveAndFlush(CharacterItem.register("shared-" + UUID.randomUUID(), "공유 이미지", ItemGrade.B,
                ItemCategory.ACCESSORY, item.getAssetKey(), "a".repeat(64)));
        itemIds.add(shared.getId());
        assertThat(call(session, delete(path(item)), null, 200).path("imageCleanupStatus").asText()).isEqualTo("RETAINED_SHARED");
        assertThat(items.existsById(shared.getId())).isTrue();
        verifyNoInteractions(storage);
    }

    @Test
    void doesNotSendLegacyAssetKeysToS3() throws Exception {
        var session = login(actor(true));
        var item = items.saveAndFlush(CharacterItem.builder().name("앱 내 모자").grade(ItemGrade.A)
                .category(ItemCategory.ACCESSORY).assetKey("chef_hat").build());
        itemIds.add(item.getId());
        assertThat(call(session, delete(path(item)), null, 200).path("imageCleanupStatus").asText()).isEqualTo("NOT_MANAGED");
        verifyNoInteractions(storage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "grade", "image", "active", "delete"})
    void requiresOperatorSessionAndCsrfForEveryMutation(String action) throws Exception {
        var operator = actor(true);
        var session = login(operator);
        var item = item(ItemGrade.A);
        assertThat(mvc.perform(mutation(item, action).session(session)).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(mutation(item, action).with(csrf())).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(mutation(item, action).with(csrf()).header("Authorization", bearer(operator)))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        allowed.remove(operator.user().getId());
        assertThat(mvc.perform(mutation(item, action).session(session).with(csrf())).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(session.isInvalid()).isTrue();
        assertThat(items.existsById(item.getId())).isTrue();
        verifyNoInteractions(storage);
    }

    @Test
    void rejectsInvalidInputsAndMissingItemsBeforeContactingS3() throws Exception {
        var session = login(actor(true));
        var item = item(ItemGrade.A);
        for (String content : List.of("{}", "{\"grade\":null}", "{\"grade\":\"C\"}")) {
            call(session, patch(path(item) + "/grade"), content, 400);
        }
        for (String content : List.of("{}", "{\"active\":null}")) call(session, patch(path(item) + "/active"), content, 400);
        for (String content : List.of("{}", "{\"name\":\"   \"}", json.writeValueAsString(Map.of("name", "모".repeat(101))))) {
            call(session, patch(path(item) + "/name"), content, 400);
        }
        var fakeImage = new MockMultipartFile("file", "not-an-image.png", "image/png", new byte[]{1, 2, 3});
        call(session, imageReplacement(item, fakeImage), null, 400);
        call(session, multipart(HttpMethod.PUT, path(item) + "/image").file(imageFile(0xff4488aa)), null, 400);
        call(session, multipart(HttpMethod.PUT, path(item) + "/image").file(imageFile(0xff4488aa))
                .part(new MockPart("expectedAssetKey", " ".getBytes(StandardCharsets.UTF_8))), null, 400);
        for (String action : List.of("name", "grade", "image", "active", "delete")) {
            var missing = CharacterItem.builder().name("없음").grade(ItemGrade.A).category(ItemCategory.EYES).assetKey("missing").build();
            org.springframework.test.util.ReflectionTestUtils.setField(missing, "id", Long.MAX_VALUE);
            call(session, mutation(missing, action), null, 404);
        }
        call(session, patch("/api/v1/admin/character-items/0/grade"), "{\"grade\":\"A\"}", 400);
        call(session, delete("/api/v1/admin/character-items/-1"), null, 400);
        verifyNoInteractions(storage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"grade", "delete", "active"})
    void waitsForConcurrentGrantAndThenPreservesTheCommittedHistory(String action) throws Exception {
        var session = login(actor(true));
        var owner = actor(false);
        var item = item(ItemGrade.A);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var grant = pool.submit(() -> new TransactionTemplate(transactions).execute(status -> {
                var user = users.findByIdForUpdate(owner.user().getId()).orElseThrow();
                var candidate = items.findActiveUnownedForGrant(user.getId(), ItemGrade.A).stream()
                        .filter(row -> row.getId().equals(item.getId())).findFirst().orElseThrow();
                locked.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("지급 잠금 대기 초과"); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                var settlement = settlements.save(RewardSettlement.settle(user, yesterday(), 1, 1, Instant.now()));
                owned.save(UserCharacterItem.acquire(user, candidate));
                grants.saveAndFlush(RewardGrant.fromSettlement(settlement, candidate, Instant.now()));
                return null;
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var modification = pool.submit(() -> {
                started.countDown();
                return mvc.perform(mutation(item, action).session(session).with(csrf())).andReturn().getResponse();
            });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> modification.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();
            grant.get(10, TimeUnit.SECONDS);
            assertThat(modification.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(action.equals("delete") ? 409 : 200);
            assertThat(items.findById(item.getId()).orElseThrow().getGrade()).isEqualTo(action.equals("grade") ? ItemGrade.S : ItemGrade.A);
            assertThat(owned.existsByUser_IdAndCharacterItem_Id(owner.user().getId(), item.getId())).isTrue();
            assertThat(grants.findAllByUser_IdAndRewardDateOrderByRewardGradeAsc(owner.user().getId(), yesterday())
                    .getFirst().getRewardGrade()).isEqualTo(ItemGrade.A);
            verifyNoInteractions(storage);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void documentsTheSessionCsrfRestrictionsAndCleanupResultInOpenApi() throws Exception {
        var api = body(mvc.perform(get("/v3/api-docs")).andReturn().getResponse());
        for (String suffix : List.of("~1name/patch", "~1grade/patch", "~1image/put", "~1active/patch", "/delete")) {
            var operation = api.at("/paths/~1api~1v1~1admin~1character-items~1{itemId}" + suffix);
            assertThat(operation.path("security").toString()).contains("adminSession").doesNotContain("bearerAuth");
            assertThat(operation.path("parameters").toString()).contains("X-CSRF-TOKEN");
            assertThat(operation.path("responses").has("404")).isTrue();
        }
        var imageRequest = api.at("/paths/~1api~1v1~1admin~1character-items~1{itemId}~1image/put/requestBody/content/multipart~1form-data/schema");
        assertThat(imageRequest.at("/properties/file/format").asText()).isEqualTo("binary");
        assertThat(imageRequest.at("/properties/expectedAssetKey/type").asText()).isEqualTo("string");
        assertThat(api.at("/components/schemas/AdminItemDeletionResponse/properties/imageCleanupStatus").toString()).contains("PENDING");
        assertThat(api.at("/components/schemas/AdminItemManagementResponse/properties").has("gradeEditable")).isTrue();
        assertThat(api.at("/components/schemas/RewardGrantResponse/properties/rewardGrade/description").asText()).contains("지급 당시");
        var file = java.nio.file.Path.of("build/verification/item-admin-fix-20261214/openapi.json");
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, api.toPrettyString());
    }

    private CharacterItem item(ItemGrade grade) throws Exception {
        String code = "manage-" + UUID.randomUUID();
        var item = items.saveAndFlush(CharacterItem.register(code, "관리 검증 모자", grade, ItemCategory.ACCESSORY,
                "item/accessory/" + code + "/" + UUID.randomUUID() + ".png",
                HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(imageBytes()))));
        itemIds.add(item.getId());
        return item;
    }

    private byte[] imageBytes() throws Exception {
        var output = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", output);
        return output.toByteArray();
    }

    private MockMultipartFile imageFile(int color) throws Exception {
        var output = new java.io.ByteArrayOutputStream();
        var image = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, color);
        javax.imageio.ImageIO.write(image, "png", output);
        return new MockMultipartFile("file", "hat.png", "image/png", output.toByteArray());
    }

    private AbstractMockHttpServletRequestBuilder<?> imageReplacement(CharacterItem item, MockMultipartFile file) {
        return multipart(HttpMethod.PUT, path(item) + "/image").file(file)
                .part(new MockPart("expectedAssetKey", item.getAssetKey().getBytes(StandardCharsets.UTF_8)));
    }

    private Actor actor(boolean operator) {
        var user = users.saveAndFlush(new User("관리검증"));
        String email = UUID.randomUUID() + "@atch.invalid";
        var account = accounts.saveAndFlush(AuthAccount.local(user, email, encoder.encode("Operator123!")));
        var actor = new Actor(user, account, email);
        actors.add(actor);
        if (operator) allowed.add(user.getId());
        return actor;
    }

    private void grant(Actor owner, CharacterItem item, boolean addOwnership) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var user = users.findByIdForUpdate(owner.user().getId()).orElseThrow();
            var saved = items.findByIdForUpdate(item.getId()).orElseThrow();
            var settlement = settlements.save(RewardSettlement.settle(user, yesterday(), 1, 1, Instant.now()));
            if (addOwnership) owned.save(UserCharacterItem.acquire(user, saved));
            grants.saveAndFlush(RewardGrant.fromSettlement(settlement, saved, Instant.now()));
        });
    }

    private MockHttpSession login(Actor actor) throws Exception {
        var result = mvc.perform(post("/admin/login").with(csrf()).param("email", actor.email()).param("password", "Operator123!"))
                .andReturn();
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/admin/items");
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private AbstractMockHttpServletRequestBuilder<?> mutation(CharacterItem item, String action) throws Exception {
        return switch (action) {
            case "name" -> patch(path(item) + "/name").contentType("application/json").content("{\"name\":\"검증 이름\"}");
            case "grade" -> patch(path(item) + "/grade").contentType("application/json").content("{\"grade\":\"S\"}");
            case "image" -> imageReplacement(item, imageFile(0xff2484bc));
            case "active" -> patch(path(item) + "/active").contentType("application/json").content("{\"active\":false}");
            default -> delete(path(item));
        };
    }

    private JsonNode call(MockHttpSession session, AbstractMockHttpServletRequestBuilder<?> request, String content, int expected) throws Exception {
        request.session(session).with(csrf());
        if (content != null) request.contentType("application/json").content(content);
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expected);
        return body(response);
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception { return json.readTree(response.getContentAsString()); }
    private JsonNode appGet(Actor actor, String path) throws Exception {
        var response = mvc.perform(get(path).header("Authorization", bearer(actor))).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return body(response);
    }
    private String path(CharacterItem item) { return "/api/v1/admin/character-items/" + item.getId(); }
    private LocalDate yesterday() { return LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1); }
    private String bearer(Actor actor) { return "Bearer " + jwt.issueAccessToken(actor.user().getId(), credentials.stamp(actor.account())); }
    private JsonNode entry(JsonNode list, CharacterItem item) {
        for (var entry : list.path("items")) if (entry.at("/item/id").asLong() == item.getId()) return entry;
        throw new AssertionError("아이템이 목록에 없습니다.");
    }
}
