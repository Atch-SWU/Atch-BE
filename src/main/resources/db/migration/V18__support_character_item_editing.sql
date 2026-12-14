-- 지급 당시의 등급을 보존하고, 현재 등급이 바뀌어도 같은 아이템을 참조하게 한다.
ALTER TABLE reward_grants
    DROP CONSTRAINT fk_reward_grants_item_grade,
    ADD CONSTRAINT fk_reward_grants_character_item
        FOREIGN KEY (character_item_id) REFERENCES character_items (id);

ALTER TABLE character_items
    DROP CONSTRAINT uq_character_items_id_grade,
    DROP CONSTRAINT ck_character_items_registration_pair,
    ADD CONSTRAINT ck_character_items_registered_asset_hash
        CHECK (item_code IS NULL OR asset_sha256 IS NOT NULL);
