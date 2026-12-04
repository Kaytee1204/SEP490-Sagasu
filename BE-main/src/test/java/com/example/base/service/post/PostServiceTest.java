package com.example.base.service.post;

import com.example.base.dto.post.CategoryDto;
import com.example.base.dto.post.OfficeReceiptDto;
import com.example.base.dto.post.PostDetailDto;
import com.example.base.dto.post.PostPageDto;
import com.example.base.dto.post.PostSearchFilter;
import com.example.base.dto.post.PostSummaryDto;
import com.example.base.entity.Account;
import com.example.base.entity.AccountRole;
import com.example.base.entity.AccountStatus;
import com.example.base.entity.Category;
import com.example.base.entity.ItemReceipt;
import com.example.base.entity.Post;
import com.example.base.entity.StorageLocation;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.mapper.PostMapper;
import com.example.base.repository.CategoryRepository;
import com.example.base.repository.ClaimRepository;
import com.example.base.repository.ItemReceiptRepository;
import com.example.base.repository.PostRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PostServiceTest {

    @Mock
    private PostRepository posts;
    @Mock
    private PostMapper mapper;
    @Mock
    private CategoryRepository categories;
    @Mock
    private ItemReceiptRepository receipts;
    @Mock
    private ClaimRepository claims;

    @InjectMocks
    private PostService service;

    // UTC123 - listVisible with empty filter queries findVisibleIds and attaches office receipts
    @Test
    void utc123_listVisible_whenEmptyFilter_usesFindVisibleIdsAndAttachesOfficeReceipts() {
        Account owner = account(5L);
        Category cat = category(3L, "Wallet");
        Post p1 = foundPost(1L, owner, cat);
        Post p2 = foundPost(2L, owner, cat);
        Post p3 = foundPost(3L, owner, cat);
        ItemReceipt receipt = officeReceipt(2L, owner, cat);

        when(posts.findVisibleIds(PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(1L, 2L, 3L), PageRequest.of(0, 20), 3));
        when(posts.findVisibleByIds(List.of(1L, 2L, 3L))).thenReturn(List.of(p3, p1, p2));
        when(receipts.findPublicIntakes(List.of(1L, 2L, 3L))).thenReturn(List.of(receipt));
        PostSummaryDto s1 = mock(PostSummaryDto.class);
        PostSummaryDto s2 = mock(PostSummaryDto.class);
        PostSummaryDto s3 = mock(PostSummaryDto.class);
        when(mapper.toSummary(p1, null)).thenReturn(s1);
        when(mapper.toSummary(eq(p2), any(OfficeReceiptDto.class))).thenReturn(s2);
        when(mapper.toSummary(p3, null)).thenReturn(s3);

        PostPageDto result = service.listVisible(1, 20);

        assertEquals(List.of(s1, s2, s3), result.content());
        verify(posts, never()).searchVisibleIds(any(), any(), any(), any(), any(), any(), any());
    }

    // UTC124 - listVisible with filter uses searchVisibleIds
    @Test
    void utc124_listVisible_whenFilterProvided_usesSearchVisibleIds() {
        PostSearchFilter filter = new PostSearchFilter("wallet", null, "LOST", "", null, null);
        when(posts.searchVisibleIds("wallet", null, "LOST", "", null, null, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PostPageDto result = service.listVisible(1, 20, filter);

        assertTrue(result.content().isEmpty());
        verify(posts, never()).findVisibleByIds(anyList());
        verify(receipts, never()).findPublicIntakes(anyList());
    }

    @Test
    void utc125_listVisible_pageZeroThrowsPaginationInvalid() {
        assertEquals(ErrorCode.POST_PAGINATION_INVALID,
                assertThrows(AppException.class, () -> service.listVisible(0, 20, PostSearchFilter.empty())).getErrorCode());
    }

    @Test
    void utc126_listVisible_sizeZeroThrowsPaginationInvalid() {
        assertEquals(ErrorCode.POST_PAGINATION_INVALID,
                assertThrows(AppException.class, () -> service.listVisible(1, 0, PostSearchFilter.empty())).getErrorCode());
    }

    // UTC127 - listVisible returns empty page and skips batch fetch and receipt lookup when no visible IDs
    @Test
    void utc127_listVisible_whenNoVisibleIds_skipsBatchFetchAndReceipts() {
        var pageable = PageRequest.of(0, 20);
        when(posts.findVisibleIds(pageable)).thenReturn(new PageImpl<>(List.of(), pageable, 0));

        PostPageDto result = service.listVisible(1, 20);

        assertTrue(result.content().isEmpty());
        assertEquals(0, result.totalElements());
        verify(posts, never()).findVisibleByIds(anyList());
        verify(receipts, never()).findPublicIntakes(anyList());
    }

    @Test
    void findTextSuggestions_whenSourcePostIsFound_returnsEmptyImmediately() {
        Account owner = account(5L);
        Category cat = category(3L, "Ví / Bóp");
        Post found = foundPost(10L, owner, cat);
        when(posts.findVisibleDetail(10L)).thenReturn(Optional.of(found));

        var suggestions = service.findTextSuggestions(10L, 5L, AccountRole.USER);

        assertTrue(suggestions.isEmpty());
        verify(posts, never()).findAllCandidateIdsForCrossMatching(any(), anyLong(), any(), any());
    }

    @Test
    void findTextSuggestions_matchesByUnicodeDescriptionAndLocationEvenWithGenericTitle() {
        Account lostOwner = account(5L);
        Account finder = account(8L);
        Category walletCat = category(3L, "Ví / Bóp");
        Category otherCat = category(9L, "Khác");

        Post lost = Post.lost(lostOwner, walletCat, "Rơi đồ hôm nay",
                "Ví da nam Pedro màu đỏ có thẻ sinh viên", "Nhà xe tòa Alpha",
                OffsetDateTime.now().minusHours(5));
        ReflectionTestUtils.setField(lost, "id", 10L);

        // Ứng viên 1: tiêu đề chung chung nhưng mô tả khớp Unicode có dấu ("ví da Pedro màu đỏ") + khu vực Alpha
        Post candMatch = Post.found(finder, otherCat, "Nhặt được đồ đánh rơi",
                "Có nhặt 1 ví da Pedro màu đỏ gần cổng", "Khu nhà xe Alpha",
                OffsetDateTime.now().minusHours(2), "P2P", null);
        ReflectionTestUtils.setField(candMatch, "id", 20L);

        // Ứng viên 2: khác dấu hoàn toàn ("vỉ nướng") -> không được khớp nhầm với "ví"
        Post candDifferentTone = Post.found(finder, otherCat, "Nhặt được vỉ nướng",
                "Vỉ sắt mới tinh", "Ký túc xá Dom B",
                OffsetDateTime.now().minusDays(20), "P2P", null);
        ReflectionTestUtils.setField(candDifferentTone, "id", 21L);

        when(posts.findVisibleDetail(10L)).thenReturn(Optional.of(lost));
        when(posts.findAllCandidateIdsForCrossMatching(eq("FOUND"), eq(10L), eq(5L), any()))
                .thenReturn(List.of(20L, 21L));
        when(posts.findVisibleByIds(List.of(20L, 21L))).thenReturn(List.of(candMatch, candDifferentTone));

        var suggestions = service.findTextSuggestions(10L, 5L, AccountRole.USER);

        assertEquals(1, suggestions.size());
        assertEquals(20L, suggestions.getFirst().id());
    }

    @Test
    void postMapper_ownerCanViewOriginalUrlWhileOtherUserCannot() {
        var storage = mock(com.example.base.storage.ImageStorage.class);
        var chat = mock(com.example.base.repository.ChatQueryRepository.class);
        PostMapper realMapper = new PostMapper(storage, chat);

        Account owner = account(5L);
        Category cat = category(3L, "Giấy tờ");
        Post post = Post.lost(owner, cat, "Mất CCCD", "Mô tả", "Alpha", OffsetDateTime.now().minusHours(1));
        ReflectionTestUtils.setField(post, "id", 99L);
        var img = new com.example.base.entity.PostImage(
                "posts/redacted.jpg", "posts/originals/raw.jpg", 0, "image/jpeg", 1024L, 800, 600, "hash");
        post.addImage(img);

        when(storage.readUrl("posts/redacted.jpg", null)).thenReturn("https://signed/redacted.jpg");
        when(storage.readUrl("posts/originals/raw.jpg", null)).thenReturn("https://signed/raw.jpg");

        PostDetailDto ownerView = realMapper.toDetail(post, 5L, AccountRole.USER, null, false);
        PostDetailDto strangerView = realMapper.toDetail(post, 999L, AccountRole.USER, null, false);

        assertEquals("https://signed/raw.jpg", ownerView.images().getFirst().originalUrl());
        assertEquals(null, strangerView.images().getFirst().originalUrl());
    }

    @Test
    void smartMatchService_neverReturnsPostsFromSameAuthorInAiOrFallbackMode() {
        var storage = mock(com.example.base.storage.ImageStorage.class);
        SmartMatchService smartMatch = new SmartMatchService(posts, storage, null);
        ReflectionTestUtils.setField(smartMatch, "aiServiceUrl", "http://127.0.0.1:1"); // force fallback

        Account sameUser = account(5L);
        Account otherUser = account(9L);
        Category walletCat = category(3L, "Ví / Bóp");

        Post lostSource = Post.lost(sameUser, walletCat, "Mất ví da Pedro màu đen",
                "Ví da nam màu đen rơi ở thư viện", "Thư viện tầng 2", OffsetDateTime.now().minusHours(4));
        ReflectionTestUtils.setField(lostSource, "id", 100L);

        Post ownFound = Post.found(sameUser, walletCat, "Mất ví da Pedro màu đen",
                "Ví da nam màu đen rơi ở thư viện", "Thư viện tầng 2", OffsetDateTime.now().minusHours(3), "P2P", null);
        ReflectionTestUtils.setField(ownFound, "id", 101L);

        Post otherFound = Post.found(otherUser, walletCat, "Nhặt được ví da Pedro màu đen",
                "Ví da nam màu đen nhặt ở thư viện", "Thư viện tầng 2", OffsetDateTime.now().minusHours(2), "P2P", null);
        ReflectionTestUtils.setField(otherFound, "id", 102L);

        when(posts.findVisibleDetail(100L)).thenReturn(Optional.of(lostSource));
        when(posts.findAllCandidateIdsForCrossMatching(eq("FOUND"), eq(100L), eq(5L), any()))
                .thenReturn(List.of(101L, 102L));
        when(posts.findVisibleByIds(List.of(101L, 102L))).thenReturn(List.of(ownFound, otherFound));

        var matches = smartMatch.findSmartMatches(100L, 5L, AccountRole.USER);

        assertFalse(matches.stream().anyMatch(m -> m.getId().equals(101L)),
                "Bài FOUND của chính chủ bài tuyệt đối không được xuất hiện trong kết quả AI Smart Match");
        assertTrue(matches.stream().anyMatch(m -> m.getId().equals(102L)),
                "Bài FOUND tương tự của người dùng khác vẫn được gợi ý bình thường");
    }

    @Test
    void smartMatchService_sendsOriginalImagesToAiWhileReturningOnlyRedactedPublicUrlsToCaller() throws Exception {
        var storage = mock(com.example.base.storage.ImageStorage.class);
        when(storage.readUrl("posts/originals/5/raw-lost.jpg", null)).thenReturn("https://cdn.test/posts/originals/5/raw-lost.jpg");
        when(storage.readUrl("posts/9/redacted-found.jpg", null)).thenReturn("https://cdn.test/posts/9/redacted-found.jpg");
        when(storage.readUrl("posts/originals/9/raw-found.jpg", null)).thenReturn("https://cdn.test/posts/originals/9/raw-found.jpg");

        java.util.concurrent.atomic.AtomicReference<String> capturedAiPayload = new java.util.concurrent.atomic.AtomicReference<>("");
        com.sun.net.httpserver.HttpServer aiStub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        aiStub.createContext("/api/match", exchange -> {
            capturedAiPayload.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            String aiJson = """
                    {
                      "matches": [
                        {
                          "id": 202,
                          "matchScore": 94.2,
                          "imageUrl": "https://cdn.test/posts/originals/9/raw-found.jpg",
                          "imageUrls": ["https://cdn.test/posts/originals/9/raw-found.jpg"]
                        },
                        {
                          "id": 999,
                          "matchScore": 88.0,
                          "imageUrl": "https://cdn.test/posts/originals/999/stale-secret.jpg"
                        }
                      ]
                    }
                    """;
            byte[] resp = aiJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        aiStub.start();
        try {
            SmartMatchService smartMatch = new SmartMatchService(posts, storage, null);
            ReflectionTestUtils.setField(smartMatch, "aiServiceUrl", "http://127.0.0.1:" + aiStub.getAddress().getPort());

            Account lostUser = account(5L);
            Account finderUser = account(9L);
            Category cardCat = category(2L, "Giấy tờ / Thẻ");

            Post lostSource = Post.lost(lostUser, cardCat, "Mất thẻ sinh viên FPT",
                    "Thẻ SV có che mã số", "Tòa Alpha", OffsetDateTime.now().minusHours(5));
            ReflectionTestUtils.setField(lostSource, "id", 201L);
            lostSource.addImage(new com.example.base.entity.PostImage(
                    "posts/5/redacted-lost.jpg", "posts/originals/5/raw-lost.jpg", 0, "image/jpeg", 1024L, 800, 600, "h1"));

            Post foundCand = Post.found(finderUser, cardCat, "Nhặt được thẻ sinh viên",
                    "Thẻ SV nhặt ở sảnh Alpha", "Tòa Alpha", OffsetDateTime.now().minusHours(3), "P2P", null);
            ReflectionTestUtils.setField(foundCand, "id", 202L);
            foundCand.addImage(new com.example.base.entity.PostImage(
                    "posts/9/redacted-found.jpg", "posts/originals/9/raw-found.jpg", 0, "image/jpeg", 1024L, 800, 600, "h2"));

            when(posts.findVisibleDetail(201L)).thenReturn(Optional.of(lostSource));
            when(posts.findAllCandidateIdsForCrossMatching(eq("FOUND"), eq(201L), eq(5L), any()))
                    .thenReturn(List.of(202L));
            when(posts.findVisibleByIds(List.of(202L))).thenReturn(List.of(foundCand));
            when(posts.findVisibleByIds(List.of(202L, 999L))).thenReturn(List.of(foundCand));

            var matches = smartMatch.findSmartMatches(201L, 5L, AccountRole.USER);

            // 1. Nội bộ Backend -> AI-service phải nhận được cả 2 ảnh gốc để so sánh chính xác 100%
            assertTrue(capturedAiPayload.get().contains("https://cdn.test/posts/originals/5/raw-lost.jpg"));
            assertTrue(capturedAiPayload.get().contains("https://cdn.test/posts/originals/9/raw-found.jpg"));

            // 2. Đầu ra trả về cho người dùng chỉ có bài đang OPEN (202L), bài cũ 999L bị loại bỏ,
            //    và URL ảnh tuyệt đối chỉ là ảnh đã che (redacted), KHÔNG có URL originals
            assertEquals(1, matches.size());
            assertEquals(202L, matches.getFirst().getId());
            assertEquals("https://cdn.test/posts/9/redacted-found.jpg", matches.getFirst().getImageUrl());
            assertEquals(List.of("https://cdn.test/posts/9/redacted-found.jpg"), matches.getFirst().getImageUrls());
        } finally {
            aiStub.stop(0);
        }
    }

    private static Account account(Long id) {
        Account a = new Account();
        a.setId(id);
        a.setEmail("u" + id + "@gmail.com");
        a.setFullName("User " + id);
        a.setRole(AccountRole.USER);
        a.setStatus(AccountStatus.ACTIVE);
        return a;
    }

    private static Category category(Long id, String name) {
        Category c = new Category();
        ReflectionTestUtils.setField(c, "categoryId", id);
        c.setName(name);
        return c;
    }

    private static Post foundPost(Long id, Account owner, Category cat) {
        Post p = Post.found(owner, cat, "Title " + id, "Desc", "Hall A",
                OffsetDateTime.now().minusDays(1), "P2P", null);
        ReflectionTestUtils.setField(p, "id", id);
        return p;
    }

    private static ItemReceipt officeReceipt(Long postId, Account officer, Category cat) {
        ItemReceipt r = ItemReceipt.walkInDraft("VP-1", officer);
        r.edit(cat, "Title", "Desc", "Good", "Hall A", OffsetDateTime.now().minusDays(1), null, null);
        r.assignLocation(StorageLocation.create("A-01", "Shelf A1", null));
        r.receiveAndPublish(officer, postId);
        return r;
    }
}

