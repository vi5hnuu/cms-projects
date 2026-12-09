package com.example.video;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * The object store, over the S3 API. Three buckets: originals (uploads, private), work (chunks between
 * tasks, private) and media (published segments and playlists, publicly readable, never overwritten
 * once a version is published).
 */
@Component
public class Storage {
    public static final String ORIGINALS = "originals";
    public static final String WORK = "work";
    public static final String MEDIA = "media";
    /** Every file under a media version is final, so any cache may keep it for a year. */
    public static final String IMMUTABLE = "public, max-age=31536000, immutable";

    final S3Client s3;
    /** Signs URLs for clients (part uploads): the host in the signature must be the one they use. */
    final S3Presigner presigner;
    /** Signs URLs for ffmpeg inside our network. */
    private final S3Presigner internalPresigner;
    private final String publicEndpoint;

    Storage(@Value("${storage.endpoint}") String endpoint,
            @Value("${storage.public-endpoint}") String publicEndpoint,
            @Value("${storage.access-key}") String accessKey,
            @Value("${storage.secret-key}") String secretKey) {
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
        var pathStyle = S3Configuration.builder().pathStyleAccessEnabled(true).build();
        this.s3 = S3Client.builder()
                .endpointOverride(URI.create(endpoint)).region(Region.US_EAST_1).credentialsProvider(credentials)
                .serviceConfiguration(pathStyle)
                // Only send checksums the API requires; S3-compatible stores differ on the optional ones.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .build();
        this.presigner = presigner(publicEndpoint, credentials, pathStyle);
        this.internalPresigner = presigner(endpoint, credentials, pathStyle);
        this.publicEndpoint = publicEndpoint;
        for (String bucket : new String[] {ORIGINALS, WORK, MEDIA}) {
            try {
                s3.createBucket(b -> b.bucket(bucket));
            } catch (BucketAlreadyOwnedByYouException alreadyThere) {
                // fine: buckets outlive the app
            }
        }
    }

    private static S3Presigner presigner(String endpoint, StaticCredentialsProvider credentials, S3Configuration cfg) {
        return S3Presigner.builder().endpointOverride(URI.create(endpoint)).region(Region.US_EAST_1)
                .credentialsProvider(credentials).serviceConfiguration(cfg).build();
    }

    /** A short-lived GET URL for ffmpeg: it reads only the byte ranges it needs. */
    public String readUrl(String bucket, String key) {
        return internalPresigner.presignGetObject(p -> p.signatureDuration(Duration.ofHours(1))
                .getObjectRequest(g -> g.bucket(bucket).key(key))).url().toString();
    }

    public String publicUrl(String bucket, String key) {
        return publicEndpoint + "/" + bucket + "/" + key;
    }

    public void put(String bucket, String key, Path file, String contentType, String cacheControl) {
        s3.putObject(b -> b.bucket(bucket).key(key).contentType(contentType).cacheControl(cacheControl),
                RequestBody.fromFile(file));
    }

    public void download(String bucket, String key, Path to) throws IOException {
        Files.deleteIfExists(to);
        s3.getObject(b -> b.bucket(bucket).key(key), to);
    }
}
