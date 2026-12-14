package com.swu.atch.reward.service;

import com.swu.atch.reward.admin.*;
import com.swu.atch.reward.asset.*;
import com.swu.atch.reward.domain.CharacterItem;
import com.swu.atch.reward.domain.ItemCategory;
import com.swu.atch.reward.domain.ItemGrade;
import com.swu.atch.reward.repository.CharacterItemRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.TransactionSystemException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AdminItemManagementServiceTest {
    @ParameterizedTest
    @MethodSource("commitFailures")
    void neverDeletesAnImageWhenTheDatabaseDeletionCommitIsUnknown(RuntimeException failure) {
        var persistence = mock(AdminItemPersistenceService.class);
        var storage = mock(CharacterAssetStorage.class);
        var service = service(persistence, storage);
        when(persistence.delete(any(), anyLong())).thenThrow(failure);
        assertThatThrownBy(() -> service.delete(new AdminPrincipal(1L, "test"), 5L)).isSameAs(failure);
        verify(persistence, never()).referencedKeys(any());
        verifyNoInteractions(storage);
    }

    static Stream<RuntimeException> commitFailures() {
        return Stream.of(new DataAccessResourceFailureException("commit response lost"),
                new TransactionSystemException("commit outcome unknown"));
    }

    @Test
    void preservesTheImageWhenReferencesCannotBeCheckedAfterTheDeletion() {
        var persistence = mock(AdminItemPersistenceService.class);
        var storage = mock(CharacterAssetStorage.class);
        var service = service(persistence, storage);
        String key = "item/accessory/hat/image.png";
        when(persistence.delete(any(), anyLong())).thenReturn(new AdminItemPersistenceService.DeletedItem(5L, key, true));
        when(persistence.referencedKeys(List.of(key))).thenThrow(new DataAccessResourceFailureException("database unavailable"));
        assertThat(service.delete(new AdminPrincipal(1L, "test"), 5L).imageCleanupStatus()).isEqualTo("PENDING");
        verifyNoInteractions(storage);
    }

    @Test
    void preservesBothImageVersionsWhenAReplacementCommitIsUncertain() throws Exception {
        var persistence = mock(AdminItemPersistenceService.class);
        var store = mock(CharacterAssetStorage.class);
        var service = service(persistence, store);
        var principal = new AdminPrincipal(1L, "test");
        var oldKey = "item/accessory/hat/original.png";
        var item = CharacterItem.builder().name("모자").grade(ItemGrade.A)
                .category(ItemCategory.ACCESSORY).assetKey(oldKey).build();
        when(persistence.imageEditTarget(principal, 5L, oldKey)).thenReturn(item);
        when(persistence.replaceImage(eq(principal), eq(5L), eq(oldKey), anyString(), anyString()))
                .thenThrow(new TransactionSystemException("commit outcome unknown"));
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), "png", output);
        var file = new MockMultipartFile("file", "replacement.png", "image/png", output.toByteArray());

        assertThatThrownBy(() -> service.replaceImage(principal, 5L, oldKey, file)).isInstanceOf(TransactionSystemException.class);
        verify(store).put(startsWith("item/accessory/catalog-5/"), any(), eq("image/png"));
        verify(store, never()).delete(anyString());
    }

    private AdminItemManagementService service(AdminItemPersistenceService persistence, CharacterAssetStorage storage) {
        @SuppressWarnings("unchecked") ObjectProvider<CharacterAssetStorage> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storage);
        var properties = new CharacterAssetProperties("https://assets.atch.cloud", "test", "ap-northeast-2", "item/");
        var urls = new CharacterAssetUrls(properties);
        return new AdminItemManagementService(persistence, mock(CharacterItemRepository.class), new RewardResponses(urls), urls, provider, properties);
    }
}
