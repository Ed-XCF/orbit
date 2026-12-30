package io.github.orbit.sandbox;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

@Component("objects")
@Profile("runtime")
final class S3Objects implements ObjectStore, AutoCloseable {
  private final String bucket;
  private final S3Client client;

  S3Objects(
      @Value("${orbit.s3.endpoint}") URI endpoint,
      @Value("${orbit.s3.region}") String region,
      @Value("${orbit.s3.bucket}") String bucket,
      @Value("${orbit.s3.access-key}") String accessKey,
      @Value("${orbit.s3.secret-key}") String secretKey,
      @Value("${orbit.s3.path-style}") boolean pathStyle) {
    this.bucket = bucket;
    client =
        S3Client.builder()
            .endpointOverride(endpoint)
            .region(Region.of(region))
            .forcePathStyle(pathStyle)
            .credentialsProvider(
                StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
            .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(15)))
            .build();
  }

  @Override
  public byte[] get(String key) throws IOException {
    try {
      return client.getObjectAsBytes(r -> r.bucket(bucket).key(key)).asByteArray();
    } catch (NoSuchKeyException absent) {
      return null;
    } catch (SdkException failure) {
      throw new IOException("Cannot read object", failure);
    }
  }

  @Override
  public void putOnce(String key, byte[] bytes) throws IOException {
    try {
      client.putObject(
          r -> r.bucket(bucket).key(key).ifNoneMatch("*"), RequestBody.fromBytes(bytes));
    } catch (SdkException failure) {
      // The caller reads and verifies the winner when publishing immutable objects.
      if (failure instanceof S3Exception s3 && s3.statusCode() == 412) return;
      throw new IOException("Cannot publish object", failure);
    }
  }

  @Override
  public List<String> keys(String prefix, String after, int limit) throws IOException {
    try {
      return client
          .listObjectsV2Paginator(
              r -> r.bucket(bucket).prefix(prefix).startAfter(after).maxKeys(limit))
          .contents()
          .stream()
          .limit(limit)
          .map(S3Object::key)
          .toList();
    } catch (SdkException failure) {
      throw new IOException("Cannot list objects", failure);
    }
  }

  @Override
  public void close() {
    client.close();
  }
}
