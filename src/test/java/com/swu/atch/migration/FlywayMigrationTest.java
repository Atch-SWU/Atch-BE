package com.swu.atch.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

// JPA 초기화 전에 데이터를 커밋하고 V3→V9→V10→V11 보존·중단·재실행을 확인
@Testcontainers
class FlywayMigrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("atch_migration_test")
            .withLabel("atch.verification", "v11")
            .withReuse(false);

    @Test
    void preservesExistingDataWhenUpgradingThroughV19AndDoesNotReapplyMigrations() throws Exception {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).isEqualTo(POSTGRES.getJdbcUrl());
            assertThat(connection.getCatalog()).isEqualTo("atch_migration_test");
            assertThat(connection.getAutoCommit()).isTrue();
        }
        var jdbc = new JdbcTemplate(dataSource);
        Flyway v3 = migration(dataSource, "3");
        assertThat(v3.migrate().migrationsExecuted).isEqualTo(3);
        v3.validate();

        long owner = jdbc.queryForObject("""
                INSERT INTO users (nickname, bio, onboarding_completed_at)
                VALUES ('기존사용자', '보존할 자기소개', TIMESTAMPTZ '2026-10-20 12:00:00+09')
                RETURNING id
                """, Long.class);
        long other = jdbc.queryForObject(
                "INSERT INTO users (nickname) VALUES ('기본설정') RETURNING id", Long.class);
        // 합성 값이며 실제 계정·인증 토큰을 사용하지 않음
        jdbc.update("""
                INSERT INTO auth_accounts (user_id, provider, email, password_hash, last_login_at)
                VALUES (?, 'LOCAL', 'preserve@atch.invalid', ?, TIMESTAMPTZ '2026-10-21 15:00:00Z')
                """, owner, UUID.randomUUID().toString());
        jdbc.update("""
                INSERT INTO auth_accounts (user_id, provider, provider_user_id)
                VALUES (?, 'GOOGLE', 'synthetic-social-identity')
                """, owner);
        jdbc.update("""
                INSERT INTO user_settings (user_id, task_switch_restriction_enabled,
                    task_switch_wait_minutes, repeat_recommendation_enabled)
                VALUES (?, false, 17, false)
                """, owner);
        jdbc.update("INSERT INTO user_settings (user_id) VALUES (?)", other);
        assertDefaults(jdbc, other);

        var before = dataSnapshot(jdbc);
        var historyV3 = jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");

        Flyway v9 = migration(dataSource, "9");
        assertThat(v9.getConfiguration().getDataSource()).isSameAs(dataSource);
        assertThat(v9.migrate().migrationsExecuted).isEqualTo(6);
        v9.validate();
        assertThat(v9.info().current().getVersion().toString()).isEqualTo("9");
        assertThat(v9.info().pending()).isEmpty();
        assertTrue(before.equals(dataSnapshot(jdbc)), "V3 사용자·인증·설정 데이터가 보존되어야 합니다.");
        assertTrue(historyV3.equals(jdbc.queryForList("""
                SELECT * FROM flyway_schema_history
                WHERE version IN ('1', '2', '3') ORDER BY installed_rank
                """)), "기존 적용 이력이 보존되어야 합니다.");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM flyway_schema_history
                WHERE success AND checksum IS NOT NULL
                """, Long.class)).isEqualTo(9);

        // 기존 identity와 기본값이 확장 이후 신규 데이터에도 동작
        long next = jdbc.queryForObject(
                "INSERT INTO users (nickname) VALUES ('확장후사용자') RETURNING id", Long.class);
        assertThat(next).isGreaterThan(other);
        jdbc.update("INSERT INTO user_settings (user_id) VALUES (?)", next);
        assertDefaults(jdbc, next);

        var afterUpgrade = dataSnapshot(jdbc);
        var historyV9 = jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
        Flyway rerun = migration(dataSource, "9");
        rerun.validate();
        assertThat(rerun.migrate().migrationsExecuted).isZero();
        assertTrue(afterUpgrade.equals(dataSnapshot(jdbc)), "재실행 시 기존 데이터가 바뀌면 안 됩니다.");
        assertTrue(historyV9.equals(jdbc.queryForList(
                "SELECT * FROM flyway_schema_history ORDER BY installed_rank")),
                "재실행 시 체크섬·순서·적용 시각을 포함한 이력이 바뀌면 안 됩니다.");
        long todoId = jdbc.queryForObject("""
                INSERT INTO todos (user_id, title, memo, start_at, due_at, current_schedule_date, all_day,
                    user_estimated_duration_minutes, user_estimate_source, selected_estimate_type, status)
                VALUES (?, '보존할 일반 작업', 'V9 기존 메모', TIMESTAMPTZ '2026-10-21 00:00:00+09',
                    TIMESTAMPTZ '2026-10-21 01:00:00+09', DATE '2026-10-21', false, 30, 'USER_INPUT', 'USER', 'PENDING')
                RETURNING id
                """, Long.class, owner);
        var todoBefore = jdbc.queryForMap("SELECT * FROM todos WHERE id=?", todoId);

        // 이 폐기 가능한 DB에만 의도적으로 만든 이전 버전의 반복 참조
        long legacyTodoId = jdbc.queryForObject("""
                INSERT INTO todos (user_id, recurrence_rule_id, recurrence_occurrence_at, title,
                    start_at, due_at, current_schedule_date, all_day, user_estimated_duration_minutes,
                    user_estimate_source, selected_estimate_type, status)
                SELECT user_id, 123456, start_at, '중단 검증 전용 합성 행', start_at, due_at,
                    current_schedule_date, all_day, user_estimated_duration_minutes,
                    user_estimate_source, selected_estimate_type, status FROM todos WHERE id=?
                RETURNING id
                """, Long.class, todoId);
        Flyway guarded = migration(dataSource, "10");
        var failure = assertThrows(FlywayException.class, guarded::migrate);
        assertThat(failure.getMessage()).contains("existing recurrence references require review");
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.repeat_patterns')", String.class)).isNull();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema='public' AND table_name='todos' AND column_name='recurrence_period_start_date'
                """, Long.class)).isZero();
        assertTrue(historyV9.equals(jdbc.queryForList(
                "SELECT * FROM flyway_schema_history ORDER BY installed_rank")),
                "중단된 V10은 기존 적용 이력을 바꾸면 안 됩니다.");
        assertThat(jdbc.update("DELETE FROM todos WHERE id=? AND recurrence_rule_id=123456", legacyTodoId))
                .isEqualTo(1);

        Flyway v10 = migration(dataSource, "10");
        assertThat(v10.getConfiguration().getDataSource()).isSameAs(dataSource);
        assertThat(v10.migrate().migrationsExecuted).isEqualTo(1);
        v10.validate();
        assertThat(v10.info().current().getVersion().toString()).isEqualTo("10");
        assertThat(v10.info().pending()).isEmpty();
        assertThat(jdbc.queryForList("""
                SELECT version FROM flyway_schema_history ORDER BY installed_rank
                """, String.class)).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM flyway_schema_history WHERE success AND checksum IS NOT NULL
                """, Long.class)).isEqualTo(10);
        assertTrue(historyV9.equals(jdbc.queryForList("""
                SELECT * FROM flyway_schema_history WHERE version <> '10' ORDER BY installed_rank
                """)), "V10 이후에도 V1~V9 이력이 그대로 유지되어야 합니다.");
        assertTrue(afterUpgrade.equals(dataSnapshot(jdbc)), "V10 이후에도 사용자·인증·설정 데이터가 보존되어야 합니다.");
        var todoAfter = jdbc.queryForMap("SELECT * FROM todos WHERE id=?", todoId);
        assertThat(todoAfter).containsKey("recurrence_period_start_date");
        assertThat(todoAfter.remove("recurrence_period_start_date")).isNull();
        assertThat(todoAfter).isEqualTo(todoBefore);

        var historyV10 = jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
        Flyway rerunV10 = migration(dataSource, "10");
        rerunV10.validate();
        assertThat(rerunV10.migrate().migrationsExecuted).isZero();
        assertTrue(historyV10.equals(jdbc.queryForList(
                "SELECT * FROM flyway_schema_history ORDER BY installed_rank")),
                "V10 재실행 시 체크섬·순서·적용 시각을 포함한 이력이 바뀌면 안 됩니다.");
        assertTrue(afterUpgrade.equals(dataSnapshot(jdbc)), "V10 재실행 시 기존 데이터가 바뀌면 안 됩니다.");
        assertThat(jdbc.queryForMap("SELECT * FROM todos WHERE id=?", todoId))
                .containsAllEntriesOf(todoBefore).containsEntry("recurrence_period_start_date", null);
        long patternId = jdbc.queryForObject("""
                INSERT INTO repeat_patterns(user_id, task_name, frequency, scheduled_time,
                    occurrence_count, status, last_occurrence_date)
                VALUES (?, 'V10 보존 패턴', 'DAILY', TIME '09:00', 3, 'DETECTING', DATE '2026-10-21')
                RETURNING id
                """, Long.class, owner);
        long ruleId = jdbc.queryForObject("""
                INSERT INTO recurrence_rules(user_id, source_pattern_id, task_name, frequency,
                    scheduled_time, default_deadline_offset_minutes, default_user_estimated_duration_minutes, enabled)
                VALUES (?, ?, 'V10 보존 규칙', 'DAILY', TIME '09:00', 60, 30, true) RETURNING id
                """, Long.class, owner, patternId);
        jdbc.update("""
                INSERT INTO todos(user_id, recurrence_rule_id, recurrence_occurrence_at,
                    recurrence_period_start_date, title, start_at, due_at, current_schedule_date, all_day,
                    user_estimated_duration_minutes, user_estimate_source, selected_estimate_type, status)
                SELECT user_id, ?, start_at, current_schedule_date, 'V10 보존 반복 작업', start_at, due_at,
                    current_schedule_date, all_day, user_estimated_duration_minutes,
                    'RECURRENCE_TEMPLATE', selected_estimate_type, status FROM todos WHERE id=?
                """, ruleId, todoId);
        var domainBeforeV11 = v10DomainSnapshot(jdbc);
        Flyway v11 = migration(dataSource, "11");
        assertThat(v11.getConfiguration().getDataSource()).isSameAs(dataSource);
        assertThat(v11.migrate().migrationsExecuted).isEqualTo(1);
        v11.validate();
        assertThat(v11.info().current().getVersion().toString()).isEqualTo("11");
        assertThat(v11.info().pending()).isEmpty();
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM flyway_schema_history WHERE success AND checksum IS NOT NULL
                """, Long.class)).isEqualTo(11);
        assertTrue(historyV10.equals(jdbc.queryForList("""
                SELECT * FROM flyway_schema_history WHERE version <> '11' ORDER BY installed_rank
                """)), "V11 이후에도 기존 체크섬·순서·적용 시각이 유지되어야 합니다.");
        assertTrue(afterUpgrade.equals(dataSnapshot(jdbc)), "V11 이후에도 사용자·인증·설정이 보존되어야 합니다.");
        assertThat(v10DomainSnapshot(jdbc)).isEqualTo(domainBeforeV11);
        for (String table : List.of("character_items", "user_character_items", "user_equipped_items",
                "reward_settlements", "reward_grants")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class)).isZero();
        }
        var historyV11 = jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
        Flyway rerunV11 = migration(dataSource, "11");
        rerunV11.validate();
        assertThat(rerunV11.migrate().migrationsExecuted).isZero();
        assertTrue(historyV11.equals(jdbc.queryForList(
                "SELECT * FROM flyway_schema_history ORDER BY installed_rank")),
                "V11 재실행 시 적용 이력이 바뀌면 안 됩니다.");
        assertTrue(afterUpgrade.equals(dataSnapshot(jdbc)), "V11 재실행 시 사용자·인증·설정이 보존되어야 합니다.");
        assertThat(v10DomainSnapshot(jdbc)).isEqualTo(domainBeforeV11);
        var beforeV12 = new java.util.LinkedHashMap<String, java.util.List<String>>();
        for (String table : jdbc.queryForList("select tablename from pg_tables where schemaname='public' and tablename<>'flyway_schema_history' order by tablename", String.class)) {
            beforeV12.put(table,jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by to_jsonb(t)::text",String.class));
        }
        Flyway v12=migration(dataSource,"12");
        assertThat(v12.migrate().migrationsExecuted).isEqualTo(1);
        v12.validate();
        assertThat(v12.info().current().getVersion().toString()).isEqualTo("12");
        assertThat(v12.info().pending()).isEmpty();
        assertThat(jdbc.queryForList("SELECT * FROM flyway_schema_history WHERE version<>'12' ORDER BY installed_rank")).isEqualTo(historyV11);
        for(var item:beforeV12.entrySet()) assertThat(jdbc.queryForList("select (to_jsonb(t)-'resume_counted')::text from " + item.getKey() + " t order by to_jsonb(t)::text",String.class)).isEqualTo(item.getValue());
        for(String table:List.of("timer_switch_requests","user_daily_settlement_states")) assertThat(jdbc.queryForObject("select count(*) from "+table,Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from sessions where resume_counted is not null",Long.class)).isZero();
        var historyV12=jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(migration(dataSource,"12").migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank")).isEqualTo(historyV12);
        for(var item:beforeV12.entrySet()) assertThat(jdbc.queryForList("select (to_jsonb(t)-'resume_counted')::text from " + item.getKey() + " t order by to_jsonb(t)::text",String.class)).isEqualTo(item.getValue());
        jdbc.update("update todos set ai_estimated_duration_minutes=45 where id=?", todoId);
        var beforeV13 = new java.util.LinkedHashMap<String, java.util.List<String>>();
        for (String table : jdbc.queryForList("select tablename from pg_tables where schemaname='public' and tablename<>'flyway_schema_history'", String.class)) {
            beforeV13.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by to_jsonb(t)::text", String.class));
        }
        var v13 = migration(dataSource, "13");
        assertThat(v13.migrate().migrationsExecuted).isEqualTo(1);
        v13.validate();
        assertThat(jdbc.queryForList("select * from flyway_schema_history where version<>'13' order by installed_rank")).isEqualTo(historyV12);
        for (var item : beforeV13.entrySet()) assertThat(jdbc.queryForList("select to_jsonb(t)::text from " + item.getKey() + " t order by to_jsonb(t)::text", String.class)).isEqualTo(item.getValue());
        assertThat(jdbc.queryForObject("select count(*) from ai_drafts where todo_id=?", Long.class, todoId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select o.state from ai_operations o join ai_drafts d on d.id=o.draft_id where d.todo_id=?", String.class, todoId)).isEqualTo("LEGACY_UNKNOWN");
        assertThat(jdbc.queryForObject("select count(*) from ai_creation_requests", Long.class)).isZero();
        var historyV13 = jdbc.queryForList("select * from flyway_schema_history order by installed_rank");
        assertThat(migration(dataSource, "13").migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList("select * from flyway_schema_history order by installed_rank")).isEqualTo(historyV13);
        // V14 이전 데이터·적용 이력과 삭제 경계 백필을 함께 검증한다.
        jdbc.update("update recurrence_rules set deleted_at=CURRENT_TIMESTAMP where id=?", ruleId);
        var prior = new java.util.LinkedHashMap<String, List<String>>();
        for (String table : List.of("users", "auth_accounts", "user_settings", "todos", "repeat_patterns", "recurrence_rules", "ai_drafts", "ai_operations"))
            prior.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by to_jsonb(t)::text", String.class));
        var v14 = migration(dataSource, "14");
        assertThat(v14.getConfiguration().getDataSource()).isSameAs(dataSource);
        assertThat(v14.migrate().migrationsExecuted).isEqualTo(1);
        v14.validate();
        assertThat(jdbc.queryForList("select * from flyway_schema_history where version<>'14' order by installed_rank")).isEqualTo(historyV13);
        for (var entry : prior.entrySet()) {
            String value = entry.getKey().equals("repeat_patterns") ? "to_jsonb(t)-'all_day'-'detection_after_todo_id'"
                    : entry.getKey().equals("recurrence_rules") ? "to_jsonb(t)-'all_day'-'generation_not_before'" : "to_jsonb(t)";
            assertThat(jdbc.queryForList("select ("+value+")::text from "+entry.getKey()+" t order by ("+value+")::text", String.class))
                    .containsExactlyElementsOf(entry.getValue());
        }
        assertThat(jdbc.queryForObject("select detection_after_todo_id from repeat_patterns where id=?", Long.class, patternId))
                .isEqualTo(jdbc.queryForObject("select max(id) from todos where user_id=?", Long.class, owner));
        assertThat(jdbc.queryForObject("select all_day=false and generation_not_before=updated_at from recurrence_rules where id=?", Boolean.class, ruleId)).isTrue();
        var historyV14 = jdbc.queryForList("select * from flyway_schema_history order by installed_rank");
        assertThat(v14.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList("select * from flyway_schema_history order by installed_rank")).isEqualTo(historyV14);
        var beforeV15 = new java.util.LinkedHashMap<String, List<String>>();
        for (String table : jdbc.queryForList("select tablename from pg_tables where schemaname='public' and tablename<>'flyway_schema_history'", String.class))
            beforeV15.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by to_jsonb(t)::text", String.class));
        var v15 = migration(dataSource, "15");
        assertThat(v15.getConfiguration().getDataSource()).isSameAs(dataSource);
        assertThat(v15.migrate().migrationsExecuted).isEqualTo(1);
        v15.validate();
        assertThat(jdbc.queryForList("select * from flyway_schema_history where version<>'15' order by installed_rank")).isEqualTo(historyV14);
        for (var entry : beforeV15.entrySet())
            assertThat(jdbc.queryForList("select to_jsonb(t)::text from " + entry.getKey() + " t order by to_jsonb(t)::text", String.class))
                    .containsExactlyElementsOf(entry.getValue());
        assertThat(v15.migrate().migrationsExecuted).isZero();
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("update todos set user_estimated_duration_minutes=null where id=?", todoId));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("update todos set user_estimated_duration_minutes=0 where id=?", todoId));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("update recurrence_rules set default_user_estimated_duration_minutes=0 where id=?", ruleId));
        assertThat(jdbc.update("""
                update todos set user_estimated_duration_minutes=null, user_estimate_source=null,
                    ai_estimated_duration_minutes=null, selected_estimate_type=null where id=?
                """, todoId)).isEqualTo(1);
        assertThat(jdbc.update("update recurrence_rules set default_user_estimated_duration_minutes=null where id=?", ruleId)).isEqualTo(1);
        long legacyItem = jdbc.queryForObject("""
                insert into character_items(name,grade,category,asset_key,active)
                values ('기존 모자','A','ACCESSORY','character/legacy-hat',true) returning id
                """, Long.class);
        jdbc.update("insert into user_character_items(user_id,character_item_id) values (?,?)", owner, legacyItem);
        jdbc.update("insert into user_equipped_items(user_id,category,character_item_id,equipped_at) values (?,'ACCESSORY',?,current_timestamp)", owner, legacyItem);
        jdbc.update("""
                insert into reward_settlements(user_id,reward_date,assigned_todo_count,completed_todo_count,completion_rate,settled_at)
                values (?,'2026-10-22',1,1,100,current_timestamp)
                """, owner);
        jdbc.update("""
                insert into reward_grants(user_id,character_item_id,reward_date,reward_grade,completion_rate,granted_at)
                values (?,?,'2026-10-22','A',100,current_timestamp)
                """, owner, legacyItem);
        var beforeV16 = new java.util.LinkedHashMap<String, List<String>>();
        for (String table : jdbc.queryForList("select tablename from pg_tables where schemaname='public' and tablename<>'flyway_schema_history'", String.class)) {
            beforeV16.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by to_jsonb(t)::text", String.class));
        }
        var historyV15 = jdbc.queryForList("select * from flyway_schema_history order by installed_rank");
        var v16 = migration(dataSource, "16");
        assertThat(v16.migrate().migrationsExecuted).isEqualTo(1);
        v16.validate();
        assertThat(jdbc.queryForList("select * from flyway_schema_history where version<>'16' order by installed_rank")).isEqualTo(historyV15);
        for (var entry : beforeV16.entrySet()) {
            String row = entry.getKey().equals("character_items") ? "(to_jsonb(t)-'item_code'-'asset_sha256')" : "to_jsonb(t)";
            assertThat(jdbc.queryForList("select " + row + "::text from " + entry.getKey() + " t order by " + row + "::text", String.class))
                    .containsExactlyElementsOf(entry.getValue());
        }
        assertThat(jdbc.queryForObject("select item_code is null and asset_sha256 is null from character_items where id=?", Boolean.class, legacyItem)).isTrue();
        assertThat(v16.migrate().migrationsExecuted).isZero();
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("update character_items set item_code='one-sided' where id=?", legacyItem));
        assertThat(jdbc.update("update character_items set item_code='legacy-hat',asset_sha256=? where id=?", "a".repeat(64), legacyItem)).isEqualTo(1);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("insert into character_items(name,grade,category,asset_key,active,item_code,asset_sha256) values ('중복 모자','A','ACCESSORY','item/duplicate.png',true,'legacy-hat',?)", "a".repeat(64)));
        var draftId = jdbc.queryForObject("select id from ai_drafts where todo_id=?", Long.class, todoId);
        var insertCreation = """
                insert into ai_creation_requests(user_id,draft_id,creation_request_id,request_hash,result_payload)
                values (?,?,?,?,cast(? as jsonb))
                """;
        var oldKey = UUID.randomUUID();
        jdbc.update(insertCreation, owner, draftId, oldKey, "a".repeat(64), "{\"id\":" + todoId + "}");
        var oldCreation = jdbc.queryForMap("select * from ai_creation_requests where user_id=? and creation_request_id=?", owner, oldKey);
        var historyV16 = jdbc.queryForList("select * from flyway_schema_history order by installed_rank");
        var v17 = migration(dataSource, "17");
        assertThat(v17.migrate().migrationsExecuted).isEqualTo(1);
        v17.validate();
        assertThat(jdbc.queryForList("select * from flyway_schema_history where version<>'17' order by installed_rank")).isEqualTo(historyV16);
        assertThat(jdbc.queryForMap("select * from ai_creation_requests where user_id=? and creation_request_id=?", owner, oldKey))
                .isEqualTo(oldCreation);
        var ordinaryKey = UUID.randomUUID();
        assertThat(jdbc.update(insertCreation, owner, null, ordinaryKey, "b".repeat(64), "{}")).isEqualTo(1);
        assertThat(jdbc.update(insertCreation, other, null, ordinaryKey, "b".repeat(64), "{}")).isEqualTo(1);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update(insertCreation, owner, null, ordinaryKey, "c".repeat(64), "{}"));
        var unusedDraftId = jdbc.queryForObject("""
                insert into ai_drafts(draft_id,user_id,expires_at)
                values (?,?,current_timestamp + interval '1 day') returning id
                """, Long.class, UUID.randomUUID(), owner);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update(insertCreation, other, unusedDraftId, UUID.randomUUID(), "d".repeat(64), "{}"));
        assertThat(v17.migrate().migrationsExecuted).isZero();

        long bundledItem = jdbc.queryForObject("""
                insert into character_items(name,grade,category,asset_key,active)
                values ('앱 내 모자','B','ACCESSORY','legacy_hat',true) returning id
                """, Long.class);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("update character_items set grade='S' where id=?", legacyItem));
        var historyV17 = jdbc.queryForList("select * from flyway_schema_history order by installed_rank");
        var beforeV18 = new java.util.LinkedHashMap<String, List<String>>();
        for (String table : List.of("character_items", "user_character_items", "user_equipped_items", "reward_settlements", "reward_grants")) {
            beforeV18.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by id", String.class));
        }

        var v18 = migration(dataSource, "18");
        assertThat(v18.migrate().migrationsExecuted).isEqualTo(1);
        v18.validate();
        assertThat(jdbc.queryForList("select * from flyway_schema_history where version<>'18' order by installed_rank")).isEqualTo(historyV17);
        for (var entry : beforeV18.entrySet()) {
            assertThat(jdbc.queryForList("select to_jsonb(t)::text from " + entry.getKey() + " t order by id", String.class))
                    .containsExactlyElementsOf(entry.getValue());
        }
        assertThat(v18.migrate().migrationsExecuted).isZero();

        assertThat(jdbc.update("update character_items set grade='S' where id=?", legacyItem)).isEqualTo(1);
        assertThat(jdbc.queryForList("select to_jsonb(t)::text from reward_grants t order by id", String.class))
                .containsExactlyElementsOf(beforeV18.get("reward_grants"));
        assertThat(jdbc.update("update character_items set asset_key=?, asset_sha256=? where id=?",
                "item/accessory/catalog-legacy/replacement.png", "b".repeat(64), bundledItem)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select item_code is null and asset_sha256 is not null from character_items where id=?",
                Boolean.class, bundledItem)).isTrue();
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("update character_items set asset_sha256=null where id=?", legacyItem));

        var historyV18 = jdbc.queryForList("select * from flyway_schema_history order by installed_rank");
        var v19 = migration(dataSource, "19");
        assertThat(v19.migrate().migrationsExecuted).isEqualTo(1);
        v19.validate();
        assertThat(jdbc.queryForList("select * from flyway_schema_history where version<>'19' order by installed_rank"))
                .isEqualTo(historyV18);
        assertThat(jdbc.queryForObject("select count(*) from guestbook_entries", Long.class)).isZero();
        assertThat(jdbc.queryForList("select to_jsonb(t)::text from reward_grants t order by id", String.class))
                .containsExactlyElementsOf(beforeV18.get("reward_grants"));
        assertThat(v19.migrate().migrationsExecuted).isZero();
        System.out.println("V3->V9->V10->V11->V12->V13->V14->V15->V16->V17->V18->V19: preserved migration history, existing rows, and historical reward grades; "
                + "legacy recurrence guard verified; rerun migrations=0; "
                + "database=atch_migration_test; container=" + POSTGRES.getContainerId());
    }

    private Flyway migration(DriverManagerDataSource dataSource, String target) {
        return Flyway.configure().dataSource(dataSource)
                .locations("classpath:db/migration").target(target)
                .cleanDisabled(true).baselineOnMigrate(false).outOfOrder(false)
                .validateOnMigrate(true).load();
    }

    private Map<String, List<Map<String, Object>>> dataSnapshot(JdbcTemplate jdbc) {
        return Map.of(
                "users", jdbc.queryForList("SELECT * FROM users ORDER BY id"),
                "auth", jdbc.queryForList("SELECT * FROM auth_accounts ORDER BY id"),
                "settings", jdbc.queryForList("SELECT * FROM user_settings ORDER BY user_id"));
    }

    private Map<String, List<Map<String, Object>>> v10DomainSnapshot(JdbcTemplate jdbc) {
        return Map.of("todos", jdbc.queryForList("SELECT * FROM todos ORDER BY id"),
                "patterns", jdbc.queryForList("SELECT * FROM repeat_patterns ORDER BY id"),
                "rules", jdbc.queryForList("SELECT * FROM recurrence_rules ORDER BY id"));
    }

    private void assertDefaults(JdbcTemplate jdbc, long userId) {
        assertThat(jdbc.queryForMap("""
                SELECT task_switch_restriction_enabled, task_switch_wait_minutes,
                    repeat_recommendation_enabled FROM user_settings WHERE user_id = ?
                """, userId)).containsEntry("task_switch_restriction_enabled", true)
                .containsEntry("task_switch_wait_minutes", 10)
                .containsEntry("repeat_recommendation_enabled", true);
    }
}
