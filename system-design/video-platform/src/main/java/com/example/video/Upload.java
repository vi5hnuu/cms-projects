package com.example.video;

/** One multipart upload: our ID, the video it creates, and the object store's own upload ID. */
public record Upload(String uploadId, String videoId, String storageUploadId, long sizeBytes, int partSize,
                     int parts, String status) {}
