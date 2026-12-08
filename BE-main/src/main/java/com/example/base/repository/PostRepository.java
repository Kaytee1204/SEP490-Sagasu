package com.example.base.repository;

import com.example.base.entity.Post;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.time.OffsetDateTime;

public interface PostRepository extends JpaRepository<Post, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<Post> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Post p where p.id=:id")
    Optional<Post> findForClaimUpdate(@Param("id") long id);

    // 2-phase public search (strictly excludes private_identifiers):
    // Phase 1 (fast ~15-25ms): exact accented, unaccented, bidirectional spaceless, substring, order-independent multi-word.
    // Phase 2 (auto-fallback when Phase 1 finds 0 rows): Damerau-Levenshtein typo & adjacent character transposition.
    String VISIBLE_BASE_PREDICATES = """
            where p.moderation_status='VISIBLE' and p.deleted_at is null and p.status <> 'RETURNED'
              and (cast(:categoryId as bigint) is null or p.category_id=cast(:categoryId as bigint))
              and (:postType='' or p.post_type=:postType)
              and (cast(:fromTime as timestamptz) is null or p.event_at >= cast(:fromTime as timestamptz))
              and (cast(:untilTime as timestamptz) is null or p.event_at < cast(:untilTime as timestamptz))
            """;

    String VISIBLE_TWO_PHASE_CTE = """
            with fast_hits as (
                select p.post_id,
                       case when :keyword='' then 4
                            when strpos(lower(concat_ws(' ', p.title, p.description, p.location_text, c.name)), lower(btrim(:keyword))) > 0 then 4
                            else 3 end as match_tier,
                       p.created_at
                from post p
                left join category c on c.category_id = p.category_id
            """ + VISIBLE_BASE_PREDICATES + """
                  and (:location='' or sagasu_fast_filter(p.location_text, sagasu_fold(p.location_text), null, :location))
                  and (:keyword='' or sagasu_fast_filter(
                      concat_ws(' ', p.title, p.description, p.location_text, c.name),
                      concat_ws(' ', p.search_folded, c.name_folded),
                      p.search_compact || coalesce(c.name_compact, ''),
                      :keyword
                  ))
            ),
            all_hits as (
                select post_id, match_tier, created_at from fast_hits
                union all
                select p.post_id,
                       case when :keyword='' then 3
                            else sagasu_match_folded(
                                concat_ws(' ', p.title, p.description, p.location_text, c.name),
                                concat_ws(' ', p.search_folded, c.name_folded),
                                :keyword
                            ) end as match_tier,
                       p.created_at
                from post p
                left join category c on c.category_id = p.category_id
            """ + VISIBLE_BASE_PREDICATES + """
                  and not exists (select 1 from fast_hits)
                  and (:keyword <> '' or :location <> '')
                  and (:location='' or sagasu_fuzzy_match(p.location_text, :location) > 0)
                  and (:keyword='' or sagasu_filter_folded(
                      concat_ws(' ', p.title, p.description, p.location_text, c.name),
                      concat_ws(' ', p.search_folded, c.name_folded),
                      :keyword
                  ))
            )
            """;

    @Query(value = VISIBLE_TWO_PHASE_CTE + " select post_id from all_hits order by match_tier desc, created_at desc, post_id desc",
            countQuery = VISIBLE_TWO_PHASE_CTE + " select count(*) from all_hits", nativeQuery = true)
    Page<Long> searchVisibleIds(@Param("keyword") String keyword, @Param("categoryId") Long categoryId,
            @Param("postType") String postType, @Param("location") String location,
            @Param("fromTime") OffsetDateTime fromTime, @Param("untilTime") OffsetDateTime untilTime,
            Pageable pageable);

    String MY_POST_IN_HISTORY = """
            (p.moderationStatus in ('REJECTED','HIDDEN') or p.status in ('RETURNED','CLOSED')
                or exists (select 1 from ItemReceipt r where r.postId=p.id))
            """;

    String MY_POST_FILTER = """
            from Post p where p.createdBy.id=:authorId and p.deletedAt is null
              and (:filter='ALL' or p.moderationStatus=:filter
                   or (:filter='ACTIVE' and not
            """ + MY_POST_IN_HISTORY + """
                   ) or (:filter='HISTORY' and
            """ + MY_POST_IN_HISTORY + """
                   ))
              and (:postType='ALL' or p.postType=:postType)
            """;

    @Query(value = "select p.id " + MY_POST_FILTER + " order by p.createdAt desc, p.id desc",
            countQuery = "select count(p) " + MY_POST_FILTER)
    Page<Long> findMyIds(@Param("authorId") long authorId, @Param("filter") String filter,
                         @Param("postType") String postType, Pageable pageable);

    default Page<Long> findMyIds(long authorId, String filter, Pageable pageable) {
        return findMyIds(authorId, filter, "ALL", pageable);
    }

    @Query("select distinct p from Post p join fetch p.category join fetch p.createdBy left join fetch p.images where p.id in :ids and p.createdBy.id=:authorId and p.deletedAt is null")
    List<Post> findMyByIds(@Param("ids") List<Long> ids, @Param("authorId") long authorId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Post p where p.id=:id and p.account.id=:ownerId and p.deletedAt is null")
    Optional<Post> findManagedForUpdate(@Param("id") long id, @Param("ownerId") long ownerId);

    @Query("select distinct p from Post p join fetch p.category join fetch p.createdBy left join fetch p.images where p.id=:id and p.account.id=:ownerId and p.deletedAt is null")
    Optional<Post> findManagedDetail(@Param("id") long id, @Param("ownerId") long ownerId);

    Optional<Post> findByIdAndAccount_IdAndDeletedAtIsNull(long id, long accountId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Post p where p.id=:id and p.account.id=:ownerId and p.deletedAt is null")
    Optional<Post> findOwnedForUpdate(@Param("id") long id, @Param("ownerId") long ownerId);

    // Page IDs before joining images so each page counts posts, not image rows.
    @Query(value = """
            select p.id from Post p where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status <> 'RETURNED'
            order by p.createdAt desc, p.id desc
            """, countQuery = """
            select count(p) from Post p where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status <> 'RETURNED'
            """)
    Page<Long> findVisibleIds(Pageable pageable);

    @Query("""
            select distinct p from Post p join fetch p.category join fetch p.createdBy left join fetch p.images
            where p.id in :ids and p.moderationStatus='VISIBLE' and p.deletedAt is null
            """)
    List<Post> findVisibleByIds(@Param("ids") List<Long> ids);

    @Query("""
            select distinct p from Post p join fetch p.category join fetch p.createdBy left join fetch p.images
            where p.id=:id and p.moderationStatus='VISIBLE' and p.deletedAt is null
            """)
    Optional<Post> findVisibleDetail(@Param("id") long id);

    @Query("""
            select distinct p from Post p join fetch p.category join fetch p.createdBy left join fetch p.images
            where p.id=:id and p.account.id=:ownerId and p.deletedAt is null
            """)
    Optional<Post> findOwnDetail(@Param("id") long id, @Param("ownerId") long ownerId);

    @Query("""
            select p.id from Post p
            where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status='OPEN'
              and p.postType=:oppositeType and p.id <> :excludeId
            order by case when p.category.categoryId = :categoryId then 0 else 1 end asc,
                     p.createdAt desc, p.id desc
            """)
    List<Long> findCandidateIdsForMatching(@Param("oppositeType") String oppositeType,
                                           @Param("categoryId") Long categoryId,
                                           @Param("excludeId") long excludeId,
                                           Pageable pageable);

    @Query("""
            select p.id from Post p
            where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status='OPEN'
              and p.postType=:oppositeType and p.id <> :excludeId
              and (:excludeAuthorId is null or (p.createdBy.id <> :excludeAuthorId and p.account.id <> :excludeAuthorId))
            order by p.createdAt desc, p.id desc
            """)
    List<Long> findAllCandidateIdsForCrossMatching(@Param("oppositeType") String oppositeType,
                                                   @Param("excludeId") long excludeId,
                                                   @Param("excludeAuthorId") Long excludeAuthorId,
                                                   Pageable pageable);

    @Query("""
            select p.id from Post p
            where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status='OPEN'
            order by p.createdAt desc, p.id desc
            """)
    List<Long> findAllOpenVisibleIds(Pageable pageable);

    @Query("""
            select p.id from Post p
            where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status='OPEN'
              and p.postType=:postType
            order by p.createdAt desc, p.id desc
            """)
    List<Long> findAllOpenVisibleIdsByType(@Param("postType") String postType);

    @Query("""
            select count(p) from Post p
            where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status='OPEN'
              and p.postType=:postType
            """)
    long countOpenVisibleByType(@Param("postType") String postType);

    @Query("""
            select distinct p.id from Post p join p.images img
            where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status='OPEN'
              and img.originalStorageKey is not null and img.originalStorageKey <> ''
            """)
    List<Long> findOpenVisibleIdsWithRedactedImages();

    @Query("""
            select distinct p from Post p join fetch p.category join fetch p.createdBy left join fetch p.images
            where p.moderationStatus='VISIBLE' and p.deletedAt is null and p.status='OPEN'
              and p.postType=:oppositeType and p.id <> :excludeId
            order by p.createdAt desc
            """)
    List<Post> findActiveCandidatesForMatching(@Param("oppositeType") String oppositeType,
                                               @Param("excludeId") long excludeId,
                                               Pageable pageable);
}
