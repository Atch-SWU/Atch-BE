package com.swu.atch.reward;

import com.swu.atch.auth.domain.AuthAccount;
import com.swu.atch.auth.repository.AuthAccountRepository;
import com.swu.atch.auth.jwt.JwtTokenService;
import com.swu.atch.auth.service.AccountCredentials;
import com.swu.atch.recurrence.domain.RecurrenceFrequency;
import com.swu.atch.recurrence.domain.RecurrenceRule;
import com.swu.atch.recurrence.domain.RepeatPattern;
import com.swu.atch.recurrence.repository.RecurrenceRuleRepository;
import com.swu.atch.recurrence.repository.RepeatPatternRepository;
import com.swu.atch.report.domain.*;
import com.swu.atch.report.repository.*;
import com.swu.atch.report.service.*;
import com.swu.atch.reward.domain.*;
import com.swu.atch.reward.repository.*;
import com.swu.atch.reward.service.CharacterService;
import com.swu.atch.reward.dto.request.EquipCharacterItemRequest;
import com.swu.atch.support.IsolatedAuthIntegrationTest;
import com.swu.atch.todo.domain.*;
import com.swu.atch.todo.repository.TodoRepository;
import com.swu.atch.todo.service.TodoSchedulePolicy;
import com.swu.atch.user.domain.User;
import com.swu.atch.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@TestPropertySource(properties = "springdoc.api-docs.enabled=true")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Transactional
class RewardIntegrationTest extends IsolatedAuthIntegrationTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate DAY = LocalDate.of(2026, 11, 5);
    private static final Instant NOW = DAY.atTime(12, 0).atZone(SEOUL).toInstant();
    private static final AtomicReference<Instant> TIME = new AtomicReference<>(NOW);
    @TestBean(name = "todoSchedulePolicy", methodName = "schedule", enforceOverride = true)
    private TodoSchedulePolicy schedule;
    static TodoSchedulePolicy schedule() {
        return new TodoSchedulePolicy(new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return TIME.get(); }
        });
    }
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired UserRepository users;
    @Autowired AuthAccountRepository accounts;
    @Autowired AccountCredentials credentials;
    @Autowired JwtTokenService jwt;
    @Autowired PasswordEncoder encoder;
    @Autowired TodoRepository todos;
    @Autowired RecurrenceRuleRepository rules;
    @Autowired RepeatPatternRepository patterns;
    @Autowired TodoDailySnapshotRepository snapshots;
    @Autowired UserDailySettlementStateRepository states;
    @Autowired CharacterItemRepository items;
    @Autowired UserCharacterItemRepository owned;
    @Autowired UserEquippedItemRepository equipped;
    @Autowired RewardSettlementRepository settlements;
    @Autowired RewardGrantRepository grants;
    @Autowired DailySettlementService daily;
    @Autowired CharacterService characters;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired PlatformTransactionManager transactions;
    private record Actor(long id, String stamp, String token) { }
    @BeforeEach void resetClock() { TIME.set(NOW); }

    @Test void newUserHasFourEmptySlotsAndNoInventedPastSettlement() throws Exception {
        var a = actor();
        var current = call(a, get("/api/v1/character"), null, 200);
        assertThat(current.path("slots").size()).isEqualTo(4);
        assertThat(current.path("slots").get(0).path("category").asText()).isEqualTo("COLOR");
        current.path("slots").forEach(s -> assertThat(s.path("item").isNull()).isTrue());
        assertThat(current.path("collection").path("allActiveItemsCollected").asBoolean()).isFalse();
        assertThat(call(a, get("/api/v1/character/items"), null, 200).path("items").isEmpty()).isTrue();
        var catalog = call(a, get("/api/v1/character/items/catalog"), null, 200);
        assertThat(catalog.path("items").isEmpty()).isTrue();
        assertThat(catalog.path("totalElements").asLong()).isZero();
        assertThat(catalog.path("page").asInt()).isZero();
        assertThat(catalog.path("size").asInt()).isEqualTo(20);
        assertThat(catalog.path("asOf").asText()).isEqualTo(NOW.toString());
        call(a, get("/api/v1/rewards/settlements/" + DAY.minusDays(1)), null, 404);
        assertThat(settlements.count()).isZero();
    }

    @ParameterizedTest @CsvSource({"0,0,0", "4,1,0", "4,2,1", "4,3,2", "4,4,3"})
    void settlesExactGradesAndNoGrantDaysFromFinalSnapshots(int assigned, int completed, int count) throws Exception {
        var a = actor(); catalog(); history(a, DAY.minusDays(1), DAY, assigned, completed);
        var row = detail(a, DAY.minusDays(1));
        assertThat(row.path("assignedTodoCount").asInt()).isEqualTo(assigned);
        assertThat(row.path("completedTodoCount").asInt()).isEqualTo(completed);
        assertThat(row.path("eligibleGrades").size()).isEqualTo(count);
        assertThat(row.path("grants").size()).isEqualTo(count);
        assertThat(settlements.count()).isEqualTo(1);
        assertThat(grants.count()).isEqualTo(count); assertThat(owned.count()).isEqualTo(count);
        assertThat(detail(a, DAY.minusDays(1))).isEqualTo(row);
    }

    @ParameterizedTest @CsvSource({
            "25,12,48,B,50,2,1", "3,1,33.33,B,50,16.67,1", "4,2,50,A,75,25,1",
            "4,3,75,S,100,25,1", "4,4,100,NONE,0,0,0", "0,0,0,NONE,0,0,0"})
    void progressReturnsTheNextUnreachedGradeAndExactTodoCount(int assigned, int completed, String percent,
            String grade, int threshold, String remaining, int count) throws Exception {
        var a = actor();
        catalog();
        for (int i = 0; i < assigned; i++) todo(a, DAY, i < completed);

        var progress = progress(a);
        assertThat(progress.path("date").asText()).isEqualTo(DAY.toString());
        assertThat(progress.path("asOf").asText()).isEqualTo(NOW.toString());
        assertThat(progress.path("assignedTodoCount").asInt()).isEqualTo(assigned);
        assertThat(progress.path("completedTodoCount").asInt()).isEqualTo(completed);
        assertThat(progress.path("completionPercent").decimalValue()).isEqualByComparingTo(percent);
        var target = progress.path("nextReward");
        if (grade.equals("NONE")) {
            assertThat(target.isNull()).isTrue();
        } else {
            assertThat(target.path("grade").asText()).isEqualTo(grade);
            assertThat(target.path("targetCompletionPercent").asInt()).isEqualTo(threshold);
            assertThat(target.path("remainingPercentagePoints").decimalValue()).isEqualByComparingTo(remaining);
            assertThat(target.path("remainingTodoCount").asInt()).isEqualTo(count);
        }
        assertThat(settlements.count()).isZero();
        assertThat(grants.count()).isZero();
        assertThat(owned.count()).isZero();
    }

    @Test void progressSkipsGradesWithNoActiveUnownedItemForTheCurrentUser() throws Exception {
        var a = actor();
        var other = actor();
        var catalog = catalog();
        own(a, catalog.get(0));
        own(other, catalog.get(1));
        var inactive = item(ItemGrade.B, ItemCategory.BACKGROUND);
        jdbc.update("update character_items set active=false where id=?", inactive.getId());
        em.clear();
        todo(a, DAY, false);

        assertThat(progress(a).path("nextReward").path("grade").asText()).isEqualTo("A");
        own(a, catalog.get(1));
        assertThat(progress(a).path("nextReward").path("grade").asText()).isEqualTo("S");
        own(a, catalog.get(2));
        assertThat(progress(a).path("nextReward").isNull()).isTrue();
        assertThat(grants.count()).isZero();
    }

    @Test void progressCountsRolledAndRecurringTodosButExcludesOtherDatesDeletedAndOtherOwners() throws Exception {
        var a = actor();
        var other = actor();
        catalog();
        var carried = todo(a, DAY.minusDays(1), false);
        todo(a, DAY.minusDays(1), true);
        todo(a, DAY.plusDays(1), false);
        todo(a, DAY, true).softDelete(NOW);
        todo(other, DAY, true);
        var user = users.getReferenceById(a.id());
        LocalTime start = LocalTime.of(8, 0);
        var yesterday = DAY.minusDays(1);
        var pattern = RepeatPattern.builder().user(user).taskName("매일 복습")
                .frequency(RecurrenceFrequency.DAILY).scheduledTime(start)
                .occurrenceCount(2).lastOccurrenceDate(yesterday).build();
        pattern.observe(2, yesterday, true, NOW.minusSeconds(86400));
        pattern.register();
        patterns.saveAndFlush(pattern);
        var rule = rules.saveAndFlush(RecurrenceRule.builder().user(user).sourcePattern(pattern).taskName("매일 복습")
                .scheduledTime(start).defaultDeadlineOffsetMinutes(60)
                .generationNotBefore(yesterday.atStartOfDay(SEOUL).toInstant()).build());

        var progress = progress(a);
        assertThat(progress.path("assignedTodoCount").asInt()).isEqualTo(2);
        assertThat(progress.path("completedTodoCount").asInt()).isZero();
        assertThat(todos.findById(carried.getId()).orElseThrow().getCurrentScheduleDate()).isEqualTo(DAY);
        assertThat(todos.existsByRecurrenceRuleIdAndRecurrencePeriodStartDate(rule.getId(), DAY)).isTrue();
        assertThat(progress(a)).isEqualTo(progress);
        assertThat(grants.count()).isZero();
    }

    @Test void progressTracksCompletionReopenAndDeletionThenTheNextSeoulDay() throws Exception {
        var a = actor();
        catalog();
        var completed = todo(a, DAY, false);
        var deleted = todo(a, DAY, false);
        assertThat(progress(a).path("nextReward").path("grade").asText()).isEqualTo("B");

        call(a, post("/api/v1/todos/" + completed.getId() + "/complete"), null, 200);
        assertThat(progress(a).path("nextReward").path("grade").asText()).isEqualTo("A");
        call(a, post("/api/v1/todos/" + completed.getId() + "/reopen"), null, 200);
        assertThat(progress(a).path("nextReward").path("grade").asText()).isEqualTo("B");
        call(a, delete("/api/v1/todos/" + deleted.getId()), null, 204);
        call(a, post("/api/v1/todos/" + completed.getId() + "/complete"), null, 200);
        assertThat(progress(a).path("nextReward").isNull()).isTrue();
        assertThat(grants.count()).isZero();

        var tomorrow = DAY.plusDays(1);
        TIME.set(tomorrow.atStartOfDay(SEOUL).toInstant());
        var nextDay = progress(a);
        assertThat(nextDay.path("date").asText()).isEqualTo(tomorrow.toString());
        assertThat(nextDay.path("assignedTodoCount").asInt()).isZero();
        assertThat(nextDay.path("nextReward").isNull()).isTrue();
        assertThat(grants.count()).isEqualTo(3);
    }

    @Test void exhaustedCategoriesAndGradesNeverAccumulateRetroactiveRewardsForNewItems() throws Exception {
        var a = actor();
        var color = item(ItemGrade.B, ItemCategory.COLOR); var eyes = item(ItemGrade.B, ItemCategory.EYES);
        history(a, DAY.minusDays(3), DAY, 1, 1);
        var before = results(a, DAY.minusDays(3), DAY.minusDays(1));
        assertThat(settlements.count()).isEqualTo(3);
        assertThat(grants.count()).isEqualTo(2);
        assertThat(owned.findAllByUser_IdOrderByAcquiredAtDescIdDesc(a.id()))
                .extracting(x -> x.getCharacterItem().getId()).containsExactlyInAnyOrder(color.getId(), eyes.getId());
        assertThat(before.path("items").get(0).path("grants").isEmpty()).isTrue();
        assertThat(call(a, get("/api/v1/character"), null, 200).path("collection").path("allActiveItemsCollected").asBoolean()).isTrue();
        var added = item(ItemGrade.B, ItemCategory.BACKGROUND);
        assertThat(results(a, DAY.minusDays(3), DAY.minusDays(1)).path("items")).isEqualTo(before.path("items"));
        assertThat(grants.count()).isEqualTo(2);
        assertThat(call(a, get("/api/v1/character"), null, 200).path("collection").path("allActiveItemsCollected").asBoolean()).isFalse();
        todo(a, DAY, true);
        TIME.set(NOW.plusSeconds(86400));
        var next = detail(a, DAY);
        assertThat(next.path("grants").size()).isEqualTo(1);
        assertThat(next.path("grants").get(0).path("item").path("id").asLong()).isEqualTo(added.getId());
        assertThat(grants.count()).isEqualTo(3);
        assertThat(results(a, DAY.minusDays(3), DAY.minusDays(1)).path("items")).isEqualTo(before.path("items"));
    }

    @Test void inactiveOwnedItemsRemainUsableAndSamePutAndDeleteAreIdempotent() throws Exception {
        var a = actor(); var first = item(ItemGrade.B, ItemCategory.COLOR); var second = item(ItemGrade.A, ItemCategory.COLOR);
        own(a, first); own(a, second);
        jdbc.update("update character_items set active=false where id=?", first.getId()); em.clear();
        var put = put("/api/v1/character/equipment/COLOR");
        var initial = call(a, put, Map.of("characterItemId", first.getId()), 200);
        assertThat(initial.path("item").path("active").asBoolean()).isFalse();
        TIME.set(NOW.plusSeconds(60));
        assertThat(call(a, put("/api/v1/character/equipment/COLOR"), Map.of("characterItemId", first.getId()), 200)).isEqualTo(initial);
        var changed = call(a, put("/api/v1/character/equipment/COLOR"), Map.of("characterItemId", second.getId()), 200);
        assertThat(changed.path("equippedAt").asText()).isEqualTo(TIME.get().toString());
        assertThat(equipped.findAllByUser_IdOrderByCategoryAsc(a.id())).hasSize(1);
        call(a, delete("/api/v1/character/equipment/COLOR"), null, 204);
        call(a, delete("/api/v1/character/equipment/COLOR"), null, 204);
        assertThat(owned.count()).isEqualTo(2); assertThat(equipped.count()).isZero();
    }

    @Test void enforcesOwnershipCategoryAndValidationWithoutExposingAnotherUser() throws Exception {
        var a = actor(); var b = actor(); var color = item(ItemGrade.B, ItemCategory.COLOR); var eyes = item(ItemGrade.B, ItemCategory.EYES);
        own(a, color); own(b, eyes);
        call(a, put("/api/v1/character/equipment/EYES"), Map.of("characterItemId", eyes.getId()), 404);
        call(a, put("/api/v1/character/equipment/EYES"), Map.of("characterItemId", color.getId()), 400);
        call(a, put("/api/v1/character/equipment/COLOR"), Map.of("characterItemId", 999999), 404);
        call(a, put("/api/v1/character/equipment/COLOR"), Map.of("characterItemId", 0), 400);
        call(a, put("/api/v1/character/equipment/COLOR"), Map.of(), 400);
        call(a, delete("/api/v1/character/equipment/UNKNOWN"), null, 400);
        call(a, get("/api/v1/character/items").param("size", "101"), null, 400);
        call(a, get("/api/v1/character/items").param("grade", "X"), null, 400);
        call(a, get("/api/v1/rewards/settlements/" + DAY), null, 400);
        call(a, get("/api/v1/rewards/settlements/" + DAY.plusDays(1)), null, 400);
        call(a, get("/api/v1/rewards/settlements").param("from", DAY.toString()).param("to", DAY.minusDays(1).toString()), null, 400);
        call(a, get("/api/v1/rewards/settlements").param("from", DAY.minusDays(367).toString()).param("to", DAY.minusDays(1).toString()), null, 400);
        assertThat(equipped.count()).isZero();
    }

    @Test void filtersAndPagesOwnedItemsAndSettlements() throws Exception {
        var a = actor(); var first = item(ItemGrade.B, ItemCategory.COLOR); var second = item(ItemGrade.A, ItemCategory.EYES);
        own(a, first); own(a, second);
        var page = call(a, get("/api/v1/character/items").param("size", "1"), null, 200);
        assertThat(page.path("totalElements").asInt()).isEqualTo(2); assertThat(page.path("hasNext").asBoolean()).isTrue();
        var filtered = call(a, get("/api/v1/character/items").param("grade", "B").param("category", "COLOR"), null, 200);
        assertThat(filtered.path("totalElements").asInt()).isEqualTo(1);
        assertThat(filtered.path("items").get(0).path("item").path("id").asLong()).isEqualTo(first.getId());
        // 캐릭터 조회로 생긴 오늘의 추적 상태를 별도 과거 확정 fixture로 교체한다.
        states.deleteById(a.id()); states.flush();
        history(a, DAY.minusDays(2), DAY, 0, 0);
        var rewards = call(a, get("/api/v1/rewards/settlements").param("from", DAY.minusDays(2).toString())
                .param("to", DAY.minusDays(1).toString()).param("size", "1"), null, 200);
        assertThat(rewards.path("items").get(0).path("rewardDate").asText()).isEqualTo(DAY.minusDays(1).toString());
        assertThat(rewards.path("hasNext").asBoolean()).isTrue();
    }

    @Test void catalogShowsLockedItemsAndOnlyTheViewersAcquisitionAndEquipment() throws Exception {
        var viewer = actor(); var other = actor();
        var locked = item(ItemGrade.A, ItemCategory.ACCESSORY);
        var mine = item(ItemGrade.A, ItemCategory.ACCESSORY);
        var theirs = item(ItemGrade.A, ItemCategory.ACCESSORY);
        own(viewer, mine); own(other, theirs);
        equipped.saveAndFlush(UserEquippedItem.equip(users.getReferenceById(viewer.id()), mine, NOW));
        equipped.saveAndFlush(UserEquippedItem.equip(users.getReferenceById(other.id()), theirs, NOW));
        var acquiredAt = owned.findAllByUser_IdOrderByAcquiredAtDescIdDesc(viewer.id()).getFirst().getAcquiredAt();
        em.clear();

        var page = call(viewer, get("/api/v1/character/items/catalog").param("category", "ACCESSORY"), null, 200);
        assertThat(catalogIds(page)).containsExactly(locked.getId(), mine.getId(), theirs.getId());
        var entries = new HashMap<Long, JsonNode>();
        page.path("items").forEach(row -> entries.put(row.path("item").path("id").asLong(), row));
        assertThat(entries.get(mine.getId()).path("owned").asBoolean()).isTrue();
        assertThat(entries.get(mine.getId()).path("equipped").asBoolean()).isTrue();
        assertThat(Instant.parse(entries.get(mine.getId()).path("acquiredAt").asText())).isEqualTo(acquiredAt);
        for (var id : List.of(locked.getId(), theirs.getId())) {
            assertThat(entries.get(id).path("owned").asBoolean()).isFalse();
            assertThat(entries.get(id).path("equipped").asBoolean()).isFalse();
            assertThat(entries.get(id).path("acquiredAt").isNull()).isTrue();
        }
        assertThat(catalogIds(call(viewer, get("/api/v1/character/items"), null, 200))).containsExactly(mine.getId());
        var otherPage = call(other, get("/api/v1/character/items/catalog").param("category", "ACCESSORY"), null, 200);
        assertThat(otherPage.path("items").get(1).path("owned").asBoolean()).isFalse();
        assertThat(otherPage.path("items").get(2).path("owned").asBoolean()).isTrue();
    }

    @Test void catalogAndDetailIncludeInactiveItemsOnlyForTheirOwner() throws Exception {
        var viewer = actor(); var other = actor();
        var activeOwned = item(ItemGrade.B, ItemCategory.COLOR);
        var activeLocked = item(ItemGrade.B, ItemCategory.COLOR);
        var inactiveOwned = item(ItemGrade.B, ItemCategory.COLOR);
        var inactiveTheirs = item(ItemGrade.B, ItemCategory.COLOR);
        own(viewer, activeOwned); own(viewer, inactiveOwned); own(other, inactiveTheirs);
        jdbc.update("update character_items set active=false where id in (?,?)", inactiveOwned.getId(), inactiveTheirs.getId());
        em.clear();

        var page = call(viewer, get("/api/v1/character/items/catalog"), null, 200);
        assertThat(catalogIds(page)).containsExactly(activeOwned.getId(), activeLocked.getId(), inactiveOwned.getId());
        for (var id : List.of(activeOwned.getId(), activeLocked.getId(), inactiveOwned.getId())) {
            call(viewer, get("/api/v1/character/items/" + id), null, 200);
        }
        call(viewer, get("/api/v1/character/items/" + inactiveTheirs.getId()), null, 404);
        assertThat(call(other, get("/api/v1/character/items/" + inactiveTheirs.getId()), null, 200)
                .path("active").asBoolean()).isFalse();
        call(viewer, get("/api/v1/character/items/" + Long.MAX_VALUE), null, 404);
        call(viewer, get("/api/v1/character/items/0"), null, 400);
        call(viewer, get("/api/v1/character/items/-1"), null, 400);
        call(viewer, put("/api/v1/character/equipment/COLOR"), Map.of("characterItemId", inactiveOwned.getId()), 200);
    }

    @Test void catalogFiltersAndCountsTheSameVisibleItemsAcrossPages() throws Exception {
        var viewer = actor();
        item(ItemGrade.A, ItemCategory.EYES);
        var first = item(ItemGrade.A, ItemCategory.ACCESSORY);
        item(ItemGrade.B, ItemCategory.ACCESSORY);
        var second = item(ItemGrade.A, ItemCategory.ACCESSORY);
        var hidden = item(ItemGrade.A, ItemCategory.ACCESSORY);
        own(viewer, second);
        jdbc.update("update character_items set active=false where id in (?,?)", second.getId(), hidden.getId());
        em.clear();

        for (int number = 0; number < 2; number++) {
            var page = call(viewer, get("/api/v1/character/items/catalog").param("category", "ACCESSORY")
                    .param("grade", "A").param("size", "1").param("page", Integer.toString(number)), null, 200);
            assertThat(catalogIds(page)).containsExactly(number == 0 ? first.getId() : second.getId());
            assertThat(page.path("totalElements").asLong()).isEqualTo(2);
            assertThat(page.path("totalPages").asInt()).isEqualTo(2);
            assertThat(page.path("page").asInt()).isEqualTo(number);
            assertThat(page.path("hasNext").asBoolean()).isEqualTo(number == 0);
        }
        var pastEnd = call(viewer, get("/api/v1/character/items/catalog").param("category", "ACCESSORY")
                .param("grade", "A").param("size", "1").param("page", "9"), null, 200);
        assertThat(pastEnd.path("items").isEmpty()).isTrue();
        assertThat(pastEnd.path("totalElements").asLong()).isEqualTo(2);
        assertThat(pastEnd.path("hasNext").asBoolean()).isFalse();
        assertThat(call(viewer, get("/api/v1/character/items/catalog").param("grade", "S"), null, 200)
                .path("items").isEmpty()).isTrue();
    }

    @Test void readingLockedItemDetailsNeverGrantsOwnershipOrAllowsEquipment() throws Exception {
        var viewer = actor();
        var hat = items.saveAndFlush(CharacterItem.builder().name("요리사 모자").grade(ItemGrade.A)
                .category(ItemCategory.ACCESSORY).assetKey("item/accessory/locked-hat.png").build());
        var page = call(viewer, get("/api/v1/character/items/catalog"), null, 200);
        assertThat(page.path("items").get(0).path("owned").asBoolean()).isFalse();
        var detail = call(viewer, get("/api/v1/character/items/" + hat.getId()), null, 200);
        assertThat(detail.path("name").asText()).isEqualTo("요리사 모자");
        assertThat(detail.path("grade").asText()).isEqualTo("A");
        assertThat(detail.path("assetUrl").asText()).isEqualTo("https://assets.atch.cloud/item/accessory/locked-hat.png");
        assertThat(detail.has("owned")).isFalse();
        call(viewer, put("/api/v1/character/equipment/ACCESSORY"), Map.of("characterItemId", hat.getId()), 404);
        assertThat(owned.existsByUser_IdAndCharacterItem_Id(viewer.id(), hat.getId())).isFalse();
        assertThat(equipped.findAllByUser_IdOrderByCategoryAsc(viewer.id())).isEmpty();
        assertThat(grants.count()).isZero();
    }

    @Test void catalogRejectsInvalidFiltersAndPageBounds() throws Exception {
        var viewer = actor();
        for (var value : List.of("0", "-1", "101")) {
            call(viewer, get("/api/v1/character/items/catalog").param("size", value), null, 400);
        }
        call(viewer, get("/api/v1/character/items/catalog").param("page", "-1"), null, 400);
        call(viewer, get("/api/v1/character/items/catalog").param("category", "UNKNOWN"), null, 400);
        call(viewer, get("/api/v1/character/items/catalog").param("grade", "X"), null, 400);
    }

    @Test void finalizedResultDoesNotChangeAfterTodoDeletionOrReopen() throws Exception {
        var a = actor(); catalog(); history(a, DAY.minusDays(1), DAY, 1, 1);
        var before = detail(a, DAY.minusDays(1));
        jdbc.update("update todos set status='PENDING', completed_at=null, deleted_at=? where user_id=?", java.sql.Timestamp.from(NOW), a.id());
        em.clear();
        assertThat(detail(a, DAY.minusDays(1))).isEqualTo(before);
    }

    @Test void schedulerFindsMissingRewardsEvenWhenSnapshotCursorIsAlreadyCurrent() {
        var a = actor(); history(a, DAY.minusDays(1), DAY, 0, 0);
        assertThat(users.findDailyMaintenanceCandidates(0L, DAY)).contains(a.id());
        new DailySettlementScheduler(users, daily, schedule).settlePending();
        assertThat(settlements.existsByUser_IdAndRewardDate(a.id(), DAY.minusDays(1))).isTrue();
        assertThat(users.findDailyMaintenanceCandidates(0L, DAY)).doesNotContain(a.id());
    }

    @Test void inconsistentSnapshotStopsRecoveryWithoutOverwritingIt() throws Exception {
        var a = actor(); history(a, DAY.minusDays(1), DAY, 1, 1);
        jdbc.update("update todo_daily_snapshots set snapshot_at=? where user_id=?", java.sql.Timestamp.from(NOW), a.id()); em.clear();
        call(a, get("/api/v1/rewards/settlements/" + DAY.minusDays(1)), null, 409);
        assertThat(settlements.count()).isZero();
    }

    @Test @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void longBacklogCommits31DayProgressAndNextRequestFinishes() throws Exception {
        var a = actor();
        try {
            new TransactionTemplate(transactions).execute(status -> { history(a, DAY.minusDays(32), DAY, 0, 0); return null; });
            call(a, get("/api/v1/character"), null, 503);
            assertThat(jdbc.queryForObject("select count(*) from reward_settlements where user_id=?", Long.class, a.id())).isEqualTo(31);
            call(a, get("/api/v1/character"), null, 200);
            assertThat(jdbc.queryForObject("select count(*) from reward_settlements where user_id=?", Long.class, a.id())).isEqualTo(32);
        } finally { cleanup(a); }
    }

    @Test @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void failedGrantRollsBackSnapshotSettlementOwnershipAndCursorThenRetries() throws Exception {
        var a = actor(); var catalog = catalog(); String trigger = "reward_fail_" + a.id();
        try {
            new TransactionTemplate(transactions).execute(status -> {
                states.saveAndFlush(new UserDailySettlementState(users.getReferenceById(a.id()), DAY.minusDays(1)));
                todo(a, DAY.minusDays(1), true); return null;
            });
            jdbc.execute("create function " + trigger + "() returns trigger language plpgsql as $$ begin if NEW.user_id=" + a.id()
                    + " then raise exception 'isolated reward failure'; end if; return NEW; end $$");
            jdbc.execute("create trigger " + trigger + " before insert on reward_grants for each row execute function " + trigger + "()");
            assertThat(call(a, get("/api/v1/character"), null, 503).path("code").asText()).isEqualTo("REWARD_SETTLEMENT_PENDING");
            for (String table : List.of("todo_daily_snapshots", "reward_settlements", "user_character_items", "reward_grants"))
                assertThat(jdbc.queryForObject("select count(*) from " + table + " where user_id=?", Long.class, a.id())).isZero();
            assertThat(jdbc.queryForObject("select next_settlement_date from user_daily_settlement_states where user_id=?", LocalDate.class, a.id())).isEqualTo(DAY.minusDays(1));
            jdbc.execute("drop trigger " + trigger + " on reward_grants"); jdbc.execute("drop function " + trigger + "()");
            call(a, get("/api/v1/character"), null, 200);
            assertThat(jdbc.queryForObject("select count(*) from reward_grants where user_id=?", Long.class, a.id())).isEqualTo(3);
            assertThat(jdbc.queryForObject("select count(*) from todo_daily_snapshots where user_id=?", Long.class, a.id())).isEqualTo(1);
        } finally {
            jdbc.execute("drop trigger if exists " + trigger + " on reward_grants"); jdbc.execute("drop function if exists " + trigger + "()");
            cleanup(a); catalog.forEach(i -> items.deleteById(i.getId()));
        }
    }

    @Test @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentSettlementAndEquipmentProduceOnlyOneLogicalResult() throws Exception {
        var a = actor(); var catalog = new ArrayList<>(catalog()); var pool = Executors.newFixedThreadPool(2);
        try {
            new TransactionTemplate(transactions).execute(status -> { history(a, DAY.minusDays(1), DAY, 1, 1); return null; });
            var start = new CountDownLatch(1);
            Callable<Boolean> task = () -> { start.await(5, TimeUnit.SECONDS); return daily.prepare(a.id(), a.stamp()); };
            var first = pool.submit(task); var second = pool.submit(task); start.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS)).isTrue(); assertThat(second.get(15, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject("select count(*) from reward_settlements where user_id=?", Long.class, a.id())).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from reward_grants where user_id=?", Long.class, a.id())).isEqualTo(3);
            var equip1 = pool.submit(() -> characters.equip(a.id(), a.stamp(), ItemCategory.COLOR, new EquipCharacterItemRequest(catalog.get(0).getId())));
            var equip2 = pool.submit(() -> characters.equip(a.id(), a.stamp(), ItemCategory.COLOR, new EquipCharacterItemRequest(catalog.get(0).getId())));
            assertThat(equip1.get(15, TimeUnit.SECONDS)).isEqualTo(equip2.get(15, TimeUnit.SECONDS));
            assertThat(jdbc.queryForObject("select count(*) from user_equipped_items where user_id=?", Long.class, a.id())).isEqualTo(1);
            var another = item(ItemGrade.A, ItemCategory.COLOR); catalog.add(another); own(a, another);
            var swap1 = pool.submit(() -> characters.equip(a.id(), a.stamp(), ItemCategory.COLOR, new EquipCharacterItemRequest(catalog.get(0).getId())));
            var swap2 = pool.submit(() -> characters.equip(a.id(), a.stamp(), ItemCategory.COLOR, new EquipCharacterItemRequest(another.getId())));
            assertThat(swap1.get(15, TimeUnit.SECONDS).item().id()).isEqualTo(catalog.get(0).getId());
            assertThat(swap2.get(15, TimeUnit.SECONDS).item().id()).isEqualTo(another.getId());
            assertThat(jdbc.queryForObject("select character_item_id from user_equipped_items where user_id=?", Long.class, a.id()))
                    .isIn(catalog.get(0).getId(), another.getId());
            assertThat(jdbc.queryForObject("select count(*) from user_equipped_items where user_id=?", Long.class, a.id())).isEqualTo(1);
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue(); cleanup(a); catalog.forEach(i -> items.deleteById(i.getId())); }
    }

    @Test void authenticationAndOpenApiExposeNineWorkingContractsWithoutGrantCommands() throws Exception {
        assertThat(mvc.perform(get("/api/v1/character")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/api/v1/character/items/catalog")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/api/v1/rewards/settlements")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/api/v1/rewards/progress")).andReturn().getResponse().getStatus()).isEqualTo(401);
        var api = json.readTree(mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
        int count = 0;
        for (var path : api.path("paths").properties()) for (var operation : path.getValue().properties()) {
            if (operation.getValue().path("tags").toString().contains("캐릭터")) {
                count++; assertThat(operation.getValue().path("responses").has("501")).isFalse();
                assertThat(operation.getValue().path("security").toString()).contains("bearerAuth");
            }
        }
        assertThat(count).isEqualTo(9);
        assertThat(api.path("tags").size()).isEqualTo(11);
        assertThat(api.path("tags").toString()).contains("10. 전시 방명록", "11. [운영진] 방명록 관리");
        var progress = api.at("/paths/~1api~1v1~1rewards~1progress/get");
        assertThat(progress.path("parameters").isMissingNode()).isTrue();
        var media = progress.at("/responses/200/content/application~1json");
        assertThat(media.path("schema").path("$ref").asText()).isEqualTo("#/components/schemas/RewardProgressResponse");
        var example = media.path("examples").path("B등급까지 2%p").path("value");
        assertThat(example.path("nextReward").path("remainingPercentagePoints").asInt()).isEqualTo(2);
        assertThat(media.path("examples").path("오늘 배정 없음").path("value").path("nextReward").isNull()).isTrue();
        var catalog = api.at("/paths/~1api~1v1~1character~1items~1catalog/get");
        assertThat(catalog.path("description").asText()).contains("owned=false", "미획득", "장착", "비활성");
        var parameters = catalog.path("parameters").toString();
        assertThat(parameters).contains("category", "grade", "page", "size").doesNotContain("\"name\":\"jwt\"", "userId");
        assertThat(api.at("/components/schemas/CharacterItemCatalogEntryResponse/properties").propertyNames())
                .containsExactlyInAnyOrder("item", "owned", "equipped", "acquiredAt");
        assertThat(api.at("/paths/~1api~1v1~1character~1items~1{itemId}/get/description").asText())
                .contains("활성 아이템은 미획득 상태에서도", "장착은 본인이 보유한 아이템만");
        assertThat(api.path("paths").toString()).doesNotContain("/rewards/claim", "/rewards/grant", "/rewards/settle\"");
        var out = java.nio.file.Path.of("build/verification/reward-complete-20261105/openapi.json");
        java.nio.file.Files.createDirectories(out.getParent()); java.nio.file.Files.writeString(out, api.toPrettyString());
        var catalogOut = java.nio.file.Path.of("build/verification/character-item-catalog-20261120/openapi.json");
        java.nio.file.Files.createDirectories(catalogOut.getParent()); java.nio.file.Files.writeString(catalogOut, api.toPrettyString());
    }

    private Actor actor() {
        var user = users.saveAndFlush(new User("보상검증"));
        var account = accounts.saveAndFlush(AuthAccount.local(user, UUID.randomUUID() + "@atch.invalid", encoder.encode("Reward123!")));
        var stamp = credentials.stamp(account); return new Actor(user.getId(), stamp, jwt.issueAccessToken(user.getId(), stamp));
    }
    private CharacterItem item(ItemGrade grade, ItemCategory category) {
        return items.saveAndFlush(CharacterItem.builder().name("검증아이템").grade(grade).category(category).assetKey("test/" + UUID.randomUUID()).build());
    }
    private List<CharacterItem> catalog() {
        return List.of(item(ItemGrade.B, ItemCategory.COLOR), item(ItemGrade.A, ItemCategory.EYES), item(ItemGrade.S, ItemCategory.ACCESSORY));
    }
    private void own(Actor a, CharacterItem item) { owned.saveAndFlush(UserCharacterItem.acquire(users.getReferenceById(a.id()), item)); }
    private Todo todo(Actor a, LocalDate date, boolean complete) {
        var start = date.atTime(9, 0).atZone(SEOUL).toInstant();
        var todo = Todo.builder().user(users.getReferenceById(a.id())).title("보상할일").allDay(false).startAt(start).dueAt(start.plusSeconds(3600))
                .currentScheduleDate(date).userEstimatedDurationMinutes(30).userEstimateSource(UserEstimateSource.USER_INPUT).selectedEstimateType(SelectedEstimateType.USER).build();
        if (complete) todo.complete(start.plusSeconds(1800));
        return todos.saveAndFlush(todo);
    }
    private void history(Actor a, LocalDate from, LocalDate until, int assigned, int completed) {
        var state = states.saveAndFlush(new UserDailySettlementState(users.getReferenceById(a.id()), from));
        for (var date = from; date.isBefore(until); date = date.plusDays(1)) {
            for (int i = 0; i < assigned; i++) {
                var todo = todo(a, date, i < completed);
                snapshots.saveAndFlush(TodoDailySnapshot.capture(todo, date, false, false, date.plusDays(1).atStartOfDay(SEOUL).toInstant()));
            }
            state.settle(date);
        }
        states.flush();
    }
    private JsonNode detail(Actor a, LocalDate date) throws Exception { return call(a, get("/api/v1/rewards/settlements/" + date), null, 200); }
    private JsonNode progress(Actor a) throws Exception { return call(a, get("/api/v1/rewards/progress"), null, 200); }
    private List<Long> catalogIds(JsonNode page) {
        var ids = new ArrayList<Long>();
        page.path("items").forEach(row -> ids.add(row.path("item").path("id").asLong()));
        return ids;
    }
    private JsonNode results(Actor a, LocalDate from, LocalDate to) throws Exception {
        return call(a, get("/api/v1/rewards/settlements").param("from", from.toString()).param("to", to.toString()), null, 200);
    }
    private JsonNode call(Actor a, MockHttpServletRequestBuilder request, Object body, int expected) throws Exception {
        request.header("Authorization", "Bearer " + a.token());
        if (body != null) request.contentType("application/json").content(json.writeValueAsString(body));
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expected);
        return response.getContentAsByteArray().length == 0 ? json.createObjectNode() : json.readTree(response.getContentAsString());
    }
    private void cleanup(Actor a) {
        for (String table : List.of("reward_grants", "reward_settlements", "user_equipped_items", "user_character_items", "todo_daily_snapshots", "todos", "auth_accounts"))
            jdbc.update("delete from " + table + " where user_id=?", a.id());
        jdbc.update("delete from users where id=?", a.id());
    }
}
