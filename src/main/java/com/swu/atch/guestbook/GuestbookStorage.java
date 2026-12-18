package com.swu.atch.guestbook;

import com.swu.atch.reward.asset.CharacterAssetProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

@Component
@RequiredArgsConstructor
class GuestbookStorage {
    private final ObjectProvider<S3Client> clients;
    private final CharacterAssetProperties assets;

    private S3Client client() {
        S3Client client = clients.getIfAvailable();
        if (client == null) throw GuestbookException.unavailable();
        return client;
    }

    // 아이템과 달리 갤러리 공개 여부는 매번 DB에서 확인한다.
    void upload(String key, byte[] png) {
        client().putObject(r -> r.bucket(assets.bucket()).key(key)
                .contentType("image/png").cacheControl("no-store"), RequestBody.fromBytes(png));
    }

    byte[] download(String key) {
        return client().getObjectAsBytes(r -> r.bucket(assets.bucket()).key(key)).asByteArray();
    }

    void delete(String key) {
        client().deleteObject(r -> r.bucket(assets.bucket()).key(key));
    }
}
