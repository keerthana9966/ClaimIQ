package com.claimiq;

import io.minio.*;
import io.minio.errors.ErrorResponseException;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class EvidenceStore {
    private final Path root;
    private final MinioClient s3;
    private final String bucket;

    EvidenceStore(@Value("${claimiq.documents}") String path,
                  @Value("${S3_ENDPOINT:}") String endpoint,
                  @Value("${S3_ACCESS_KEY:}") String access,
                  @Value("${S3_SECRET_KEY:}") String secret,
                  @Value("${S3_BUCKET:claimiq-evidence}") String bucket,
                  @Value("${S3_REGION:us-east-1}") String region,
                  @Value("${S3_CREATE_BUCKET:false}") boolean bootstrap) throws Exception {
        this.bucket=bucket;
        if(endpoint.isBlank()) {
            root=Files.createDirectories(Path.of(path).toAbsolutePath());
            s3=null;
        } else {
            root=null;
            s3=MinioClient.builder().endpoint(endpoint).credentials(access,secret).region(region).build();
            if(bootstrap && !s3.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
                try { s3.makeBucket(MakeBucketArgs.builder().bucket(bucket).region(region).build()); }
                catch(ErrorResponseException error) {
                    if(!"BucketAlreadyOwnedByYou".equals(error.errorResponse().code())) throw error;
                }
            }
        }
    }

    void put(UUID id,byte[] bytes,String mime) throws IOException {
        if(s3==null) { Files.write(root.resolve(id.toString()),bytes,StandardOpenOption.CREATE_NEW); return; }
        try(var stream=new ByteArrayInputStream(bytes)) {
            s3.putObject(PutObjectArgs.builder().bucket(bucket).object(id.toString()).contentType(mime)
                .stream(stream,bytes.length,-1).build());
        } catch(Exception error) { throw new IOException("Evidence storage unavailable",error); }
    }

    byte[] read(UUID id) throws IOException {
        if(s3==null) return Files.readAllBytes(root.resolve(id.toString()));
        try(var stream=s3.getObject(GetObjectArgs.builder().bucket(bucket).object(id.toString()).build())) {
            return stream.readAllBytes();
        } catch(ErrorResponseException error) {
            if("NoSuchKey".equals(error.errorResponse().code())) throw new NoSuchFileException(id.toString());
            throw new IOException("Evidence storage unavailable",error);
        } catch(Exception error) { throw new IOException("Evidence storage unavailable",error); }
    }

    void remove(UUID id) throws IOException {
        if(s3==null) { Files.deleteIfExists(root.resolve(id.toString())); return; }
        try { s3.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(id.toString()).build()); }
        catch(Exception error) { throw new IOException("Evidence cleanup failed",error); }
    }
}
