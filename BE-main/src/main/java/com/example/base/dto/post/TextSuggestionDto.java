package com.example.base.dto.post;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Gợi ý bài đăng tương tự thuần Text (KHÔNG dùng AI), đối chiếu theo:
 * 1. Danh mục (category)
 * 2. Tiêu đề (title)
 * 3. Mốc thời gian (eventAt)
 */
public record TextSuggestionDto(
        Long id,
        String postType,
        String title,
        Long categoryId,
        String categoryName,
        String locationText,
        OffsetDateTime eventAt,
        OffsetDateTime createdAt,
        String thumbnailUrl,
        String authorName,
        int matchScore,
        List<String> matchReasons,
        boolean newer
) {
}
