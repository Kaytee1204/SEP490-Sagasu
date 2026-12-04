package com.example.base.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.OffsetDateTime;

@Entity
@Table(name = "item_receipt_image")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ItemReceiptImage {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "item_receipt_image_id") private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "item_receipt_id") private ItemReceipt receipt;
    @Column(name = "storage_key", nullable = false, columnDefinition = "text") private String storageKey;
    @Column(name = "original_storage_key", columnDefinition = "text") private String originalStorageKey;
    @Column(name = "image_url", columnDefinition = "text") private String imageUrl;
    @Column(name = "sort_order", nullable = false) private int sortOrder;
    @Column(name = "mime_type", length = 100) private String mimeType;
    @Column(name = "size_bytes") private Long sizeBytes;
    @Column(name = "is_sensitive", nullable = false) private boolean sensitive;
    @Column(name = "created_at", nullable = false, updatable = false) private OffsetDateTime createdAt;

    public ItemReceiptImage(String key, int order, String mime, long size) {
        this(key, null, order, mime, size);
    }
    public ItemReceiptImage(String key, String originalKey, int order, String mime, long size) {
        storageKey = key; sortOrder = order; mimeType = mime; sizeBytes = size;
        originalStorageKey = originalKey;
        createdAt = OffsetDateTime.now();
    }
    public static ItemReceiptImage intakeEvidence(String key,int order,String mime,long size) {
        ItemReceiptImage image=new ItemReceiptImage(key,order,mime,size);
        image.sensitive=true;
        return image;
    }
    void attachTo(ItemReceipt receipt) { this.receipt = receipt; }
    // DaiHV integration: retain existing public photos in the transfer receipt without re-uploading.
    public static ItemReceiptImage fromTransferredPost(PostImage image) {
        ItemReceiptImage result = new ItemReceiptImage();
        result.storageKey = image.getStorageKey(); result.imageUrl = image.getImageUrl();
        result.sortOrder = image.getSortOrder(); result.mimeType = image.getMimeType();
        result.sizeBytes = image.getSizeBytes(); result.createdAt = OffsetDateTime.now();
        return result;
    }
}
