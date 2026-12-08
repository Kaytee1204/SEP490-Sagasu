package com.example.base.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FuzzyTextMatcherTest {

    @Test
    void matchesSpacelessBidirectionally() {
        String docWithSpaces = "Ví da nam Pedro màu đen";
        assertTrue(FuzzyTextMatcher.matches(docWithSpaces, "vida"));
        assertTrue(FuzzyTextMatcher.matches(docWithSpaces, "vidanam"));
        assertTrue(FuzzyTextMatcher.matches(docWithSpaces, "mauden"));
        assertTrue(FuzzyTextMatcher.matches("Thẻ sinh viên FPT", "thesinhvien"));
        assertTrue(FuzzyTextMatcher.matches("Điện thoại iPhone 15 Pro", "iphone15"));

        // Reverse direction: post written without spaces, user searches with spaces & accents
        assertTrue(FuzzyTextMatcher.matches("Mất vida đen ở thuvien", "ví da"));
        assertTrue(FuzzyTextMatcher.matches("Mất vida đen ở thuvien", "thư viện"));
        assertTrue(FuzzyTextMatcher.matches("Nhặt được thesinhvien FPT", "thẻ sinh viên"));
    }

    @Test
    void matchesDiacriticInsensitiveAndUnaccentedSubstring() {
        String doc = "Ví da nam Pedro rơi tại Thư viện tầng 2 - Đại học FPT";
        assertTrue(FuzzyTextMatcher.matches(doc, "vi da"));
        assertTrue(FuzzyTextMatcher.matches(doc, "ví da"));
        assertTrue(FuzzyTextMatcher.matches(doc, "thu vien"));
        assertTrue(FuzzyTextMatcher.matches(doc, "vien tang"));
        assertTrue(FuzzyTextMatcher.matches(doc, "pedr"));
        assertTrue(FuzzyTextMatcher.matches(doc, "thuv"));
        assertTrue(FuzzyTextMatcher.matches("Đồng hồ thông minh", "dong ho"));
    }

    @Test
    void matchesMultiWordOrderIndependent() {
        String doc = "Ví da nam Pedro màu đen - Nhà xe Alpha";
        assertTrue(FuzzyTextMatcher.matches(doc, "đen pedro ví"));
        assertTrue(FuzzyTextMatcher.matches(doc, "alpha da đen ví"));
        assertTrue(FuzzyTextMatcher.matches(doc, "pedro alpha vi"));
        assertTrue(FuzzyTextMatcher.matches(doc, "den vida alpha"));
    }

    @Test
    void matchesTyposAndCharacterTranspositions() {
        // Adjacent character transpositions (đảo ký tự)
        assertTrue(FuzzyTextMatcher.matches("Điện thoại iPhone 15 Pro", "ipohne"));
        assertTrue(FuzzyTextMatcher.matches("Điện thoại iPhone 15 Pro", "pihone 15"));
        assertTrue(FuzzyTextMatcher.matches("Ví da nam Pedro màu đen", "pedor"));
        assertTrue(FuzzyTextMatcher.matches("Ví da nam Pedro màu đen", "iv da"));
        assertTrue(FuzzyTextMatcher.matches("Ví da nam Pedro màu đen", "vi ad"));
        assertTrue(FuzzyTextMatcher.matches("Ví da nam Pedro màu đen", "edn pedor"));
        assertTrue(FuzzyTextMatcher.matches("Thư viện tầng 2", "thu iven"));
        assertTrue(FuzzyTextMatcher.matches("Thư viện tầng 2", "htu vien"));

        // Spaceless + transposition / spelling errors combined
        assertTrue(FuzzyTextMatcher.matches("Ví da nam Pedro màu đen", "viad"));
        assertTrue(FuzzyTextMatcher.matches("Ví da nam Pedro màu đen", "den viad"));
        assertTrue(FuzzyTextMatcher.matches("Tai nghe AirPods Pro trắng", "taingeh"));
        assertTrue(FuzzyTextMatcher.matches("Tai nghe AirPods Pro trắng", "airpdos"));
        assertTrue(FuzzyTextMatcher.matches("Điện thoại Samsung Galaxy", "samsang"));
        assertTrue(FuzzyTextMatcher.matches("Điện thoại Samsung Galaxy", "samung"));
        assertTrue(FuzzyTextMatcher.matches("Điện thoại Samsung Galaxy", "dienthaoi"));
        assertTrue(FuzzyTextMatcher.matches("Thẻ sinh viên FPT", "thesinhvein"));
        assertTrue(FuzzyTextMatcher.matches("Thẻ sinh viên FPT", "tehsinhvein"));
    }

    @Test
    void ranksExactAccentedAboveUnaccentedAndAboveTypo() {
        String doc = "Ví da nam Pedro màu đen";
        int exactTier = FuzzyTextMatcher.matchTier(doc, "ví da");
        int unaccentedTier = FuzzyTextMatcher.matchTier(doc, "vi da");
        int spacelessTier = FuzzyTextMatcher.matchTier(doc, "vida");
        int typoTier = FuzzyTextMatcher.matchTier(doc, "viad");

        assertEquals(4, exactTier);
        assertEquals(3, unaccentedTier);
        assertEquals(3, spacelessTier);
        assertEquals(2, typoTier);
        assertTrue(exactTier > unaccentedTier);
        assertTrue(unaccentedTier > typoTier);
    }

    @Test
    void rejectsFalsePositivesAndDigitMutations() {
        // Short Vietnamese syllables must not cross-match inside unrelated words
        assertFalse(FuzzyTextMatcher.matches("Thư viện Đại học", "ví da"));
        assertFalse(FuzzyTextMatcher.matches("Viên đá trắng", "ví da"));

        // Distinct model numbers / codes with digits must not fuzzy-match wrong digits
        assertFalse(FuzzyTextMatcher.matches("Điện thoại iPhone 15 Pro", "ipohne 14"));
        assertFalse(FuzzyTextMatcher.matches("zq4a91bc02ef test post", "zq4a91bc02efx9"));

        // Distinct 7-char compound words at edit distance 2 must not collide
        assertFalse(FuzzyTextMatcher.matches("Máy ảnh Canon EOS", "maytinh"));
    }
}
