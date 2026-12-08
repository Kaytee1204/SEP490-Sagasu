package com.example.base.repository;

import com.example.base.entity.ItemReceipt;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface ItemReceiptRepository extends JpaRepository<ItemReceipt, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<ItemReceipt> {
    Optional<ItemReceipt> findByPostId(Long postId);
    interface ReceiptThumbnail {
        Long getReceiptId();
        String getStorageKey();
        String getImageUrl();
    }

    @Query(value = """
        select distinct on (item_receipt_id) item_receipt_id as "receiptId",
            storage_key as "storageKey", image_url as "imageUrl"
        from item_receipt_image where item_receipt_id in (:ids)
        order by item_receipt_id, is_sensitive, sort_order, item_receipt_image_id
        """, nativeQuery = true)
    List<ReceiptThumbnail> findStoredReceiptThumbnails(@Param("ids") List<Long> ids);
    boolean existsByStorageLocation_IdInAndStatusIn(java.util.Collection<Long> locations, java.util.Collection<String> statuses);
    long countByStorageLocation_IdAndStatus(Long storageLocationId, String status);

    interface LocationOccupancy {
        Long getLocationId();
        long getUsedSlots();
    }

    @Query("""
        select r.storageLocation.id as locationId, count(r.id) as usedSlots
        from ItemReceipt r
        where r.storageLocation is not null and r.status = 'IN_STORAGE'
        group by r.storageLocation.id
        """)
    List<LocationOccupancy> countInStorageByLocation();

    interface CounterItemMatch {
        Long getPostId();
        String getCode();
        String getTitle();
    }

    @Query("""
        select p.id as postId, r.receiptCode as code, p.title as title
        from ItemReceipt r join Post p on p.id = r.postId
        where r.status = 'IN_STORAGE' and r.reviewStatus = 'ACCEPTED' and r.receivedAt is not null
          and p.postType = 'FOUND' and p.custodyMode = 'OFFICE' and p.status = 'OPEN'
          and p.moderationStatus = 'VISIBLE' and p.deletedAt is null
          and (:keyword = '' or cast(function('sagasu_fuzzy_match',
               concat(coalesce(p.title, ''), ' ', coalesce(r.title, ''), ' ', coalesce(r.receiptCode, '')),
               :keyword) as integer) > 0)
        order by r.receivedAt desc, r.id desc
        """)
    List<CounterItemMatch> searchCounterClaimItems(@Param("keyword") String keyword, Pageable pageable);

    @Query("""
        select r.id from ItemReceipt r
        where r.recordedBy.id = :owner and (:filter = 'ALL' or r.status = :filter)
        and (:keyword = '' or cast(function('sagasu_fuzzy_match',
             concat(coalesce(r.title, ''), ' ', coalesce(r.receiptCode, ''), ' ', coalesce(r.foundLocation, '')),
             :keyword) as integer) > 0)
        order by r.recordedAt desc, r.id desc
        """)
    Page<Long> findIntakeIds(@Param("owner") long owner, @Param("keyword") String keyword, @Param("filter") String filter, Pageable pageable);

    @Query("select r from ItemReceipt r where r.id = :id")
    Optional<ItemReceipt> findIntake(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ItemReceipt r where r.id = :id")
    Optional<ItemReceipt> lockIntake(@Param("id") Long id);

    @Query("""
        select r from ItemReceipt r join fetch r.receivedBy left join fetch r.storageLocation
        where r.postId in :postIds and r.receivedAt is not null and r.reviewStatus = 'ACCEPTED'
        and r.status in ('IN_STORAGE', 'RETURNED')
        """)
    List<ItemReceipt> findPublicIntakes(@Param("postIds") List<Long> postIds);

    boolean existsByPostId(Long postId);

    @Query("select r.postId from ItemReceipt r where r.postId in :postIds")
    Set<Long> findPostIdsWithReceipt(@Param("postIds") List<Long> postIds);

    @Query("select distinct r from ItemReceipt r join fetch r.category join fetch r.recordedBy left join fetch r.storageLocation left join fetch r.images where r.id in :ids")
    List<ItemReceipt> findQueueDetails(@Param("ids") List<Long> ids);

}
