package com.swu.atch.reward.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.Objects;

// 캐릭터 아이템 카탈로그
@Getter
@Entity
@Table(name = "character_items")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CharacterItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private ItemGrade grade;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private ItemCategory category;

    @Column(name = "asset_key", nullable = false, length = 500)
    private String assetKey;

    // 이전 카탈로그는 null을 유지하고 운영진 등록부터 중복 요청을 식별한다.
    @Column(name = "item_code", length = 80, unique = true, updatable = false)
    private String itemCode;

    // 현재 이미지의 해시다. 예전 아이템도 운영진 화면에서 이미지를 교체하면 채워진다.
    @Column(name = "asset_sha256", length = 64)
    private String assetSha256;

    // 신규 보상 지급 가능 여부
    @Column(nullable = false)
    private boolean active;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder
    private CharacterItem(
            String name,
            ItemGrade grade,
            ItemCategory category,
            String assetKey
    ) {
        this.grade = Objects.requireNonNull(
                grade, "아이템 등급은 필수입니다."
        );
        this.category = Objects.requireNonNull(
                category, "아이템 카테고리는 필수입니다."
        );
        this.name = checkedName(name);
        this.assetKey = checkedAssetKey(assetKey);
        this.active = true;
    }

    public static CharacterItem register(String itemCode, String name, ItemGrade grade,
            ItemCategory category, String assetKey, String assetSha256) {
        if (itemCode == null || !itemCode.matches("[a-z0-9][a-z0-9-]{0,79}")) {
            throw new IllegalArgumentException("아이템 등록 코드를 확인해 주세요.");
        }
        var item = new CharacterItem(name, grade, category, assetKey);
        item.itemCode = itemCode;
        item.assetSha256 = checkedImageHash(assetSha256);
        return item;
    }

    public void rename(String name) {
        this.name = checkedName(name);
    }

    // 지급 기록의 등급은 지급 시점에 확정하고, 여기서는 이후 지급에 사용할 등급을 바꾼다.
    public void changeGrade(ItemGrade grade) {
        this.grade = Objects.requireNonNull(grade, "아이템 등급은 필수입니다.");
    }

    public void changeActive(boolean active) {
        this.active = active;
    }

    public void replaceImage(String assetKey, String assetSha256) {
        String newKey = checkedAssetKey(assetKey);
        String newHash = checkedImageHash(assetSha256);
        this.assetKey = newKey;
        this.assetSha256 = newHash;
    }

    private static String checkedName(String name) {
        String trimmedName = name == null ? "" : name.trim();
        if (trimmedName.isBlank() || trimmedName.length() > 100 || trimmedName.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("아이템 이름을 1~100자로 입력해 주세요.");
        }
        return trimmedName;
    }

    private static String checkedAssetKey(String assetKey) {
        if (assetKey == null || assetKey.isBlank() || assetKey.length() > 500) {
            throw new IllegalArgumentException("아이템 자산 키는 1~500자의 공백이 아닌 문자열이어야 합니다.");
        }
        return assetKey.trim();
    }

    private static String checkedImageHash(String assetSha256) {
        if (assetSha256 == null || !assetSha256.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("아이템 이미지 해시를 확인해 주세요.");
        }
        return assetSha256;
    }
}
