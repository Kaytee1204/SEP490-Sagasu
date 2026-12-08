package com.example.base.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shared Vietnamese & multilingual fuzzy text matcher supporting:
 * - Diacritic-insensitive matching (including đ/Đ -> d)
 * - Bidirectional spaceless matching ("vida" <-> "Ví da", "thesinhvien" <-> "Thẻ sinh viên")
 * - Unaccented substring matching ("vien tang" -> "Thư viện tầng 2", "pedr" -> "Pedro")
 * - Order-independent multi-word matching ("đen pedro ví" -> "Ví da nam Pedro màu đen")
 * - Typo & adjacent character transposition tolerance via Damerau-Levenshtein ("ipohne", "pedor", "viad", "taingeh")
 */
public final class FuzzyTextMatcher {

    private static final Pattern DIACRITICS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern NON_UNICODE_ALNUM = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern HAS_DIGIT = Pattern.compile(".*\\d.*");

    private FuzzyTextMatcher() {
    }

    public static String normalizeUnicode(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String nfc = Normalizer.normalize(input.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
        return NON_UNICODE_ALNUM.matcher(nfc).replaceAll(" ").trim().replaceAll("\\s+", " ");
    }

    public static String fold(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String lower = input.toLowerCase(Locale.ROOT)
                .replace('đ', 'd')
                .replace('ð', 'd');
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String stripped = DIACRITICS.matcher(decomposed).replaceAll("");
        return NON_UNICODE_ALNUM.matcher(stripped).replaceAll(" ").trim().replaceAll("\\s+", " ");
    }

    public static String compact(String folded) {
        if (folded == null || folded.isEmpty()) {
            return "";
        }
        return folded.replace(" ", "");
    }

    public static boolean containsDigit(String token) {
        return token != null && HAS_DIGIT.matcher(token).matches();
    }

    /**
     * Computes Optimal String Alignment (Damerau-Levenshtein) distance bounded by {@code maxDist}.
     * Returns {@code maxDist + 1} when the distance exceeds {@code maxDist}.
     */
    public static int damerauWithin(String a, String b, int maxDist) {
        if (a == null || b == null) {
            return maxDist + 1;
        }
        if (a.equals(b)) {
            return 0;
        }
        int la = a.length();
        int lb = b.length();
        if (Math.abs(la - lb) > maxDist) {
            return maxDist + 1;
        }

        int minLen = Math.min(la, lb);
        int p = 0;
        while (p < minLen && a.charAt(p) == b.charAt(p)) {
            p++;
        }
        int s = 0;
        while (s < (minLen - p) && a.charAt(la - 1 - s) == b.charAt(lb - 1 - s)) {
            s++;
        }

        int remA = la - p - s;
        int remB = lb - p - s;
        if (remA == 0) {
            return remB <= maxDist ? remB : maxDist + 1;
        }
        if (remB == 0) {
            return remA <= maxDist ? remA : maxDist + 1;
        }
        if (remA == 1 && remB == 1) {
            return 1 <= maxDist ? 1 : maxDist + 1;
        }
        if (remA == 2 && remB == 2
                && a.charAt(p) == b.charAt(p + 1)
                && a.charAt(p + 1) == b.charAt(p)) {
            return 1 <= maxDist ? 1 : maxDist + 1;
        }
        if (maxDist <= 1) {
            return maxDist + 1;
        }

        String ra = a.substring(p, p + remA);
        String rb = b.substring(p, p + remB);

        int[] prev2 = new int[remB + 1];
        int[] prev1 = new int[remB + 1];
        int[] curr = new int[remB + 1];
        for (int j = 0; j <= remB; j++) {
            prev1[j] = j;
        }

        char pa = 0;
        for (int i = 1; i <= remA; i++) {
            char ca = ra.charAt(i - 1);
            curr[0] = i;
            int rowMin = curr[0];
            char pb = 0;
            for (int j = 1; j <= remB; j++) {
                char cb = rb.charAt(j - 1);
                int cost = (ca == cb) ? 0 : 1;
                int val = Math.min(
                        Math.min(prev1[j] + 1, curr[j - 1] + 1),
                        prev1[j - 1] + cost
                );
                if (i > 1 && j > 1 && ca == pb && pa == cb) {
                    val = Math.min(val, prev2[j - 2] + 1);
                }
                curr[j] = val;
                if (val < rowMin) {
                    rowMin = val;
                }
                pb = cb;
            }
            if (rowMin > maxDist) {
                return maxDist + 1;
            }
            int[] tmp = prev2;
            prev2 = prev1;
            prev1 = curr;
            curr = tmp;
            pa = ca;
        }

        return prev1[remB] <= maxDist ? prev1[remB] : maxDist + 1;
    }

    /**
     * Match tiers (mirrors PostgreSQL {@code sagasu_fuzzy_match(doc, query)}):
     * 4 = exact accented / case-insensitive substring match
     * 3 = unaccented, spaceless, substring, or order-independent multi-word match
     * 2 = 1-edit typo or adjacent character transposition
     * 1 = 2-edit typo on long words (>= 8 chars)
     * 0 = no match
     */
    public static int matchTier(String doc, String query) {
        if (query == null || query.isBlank()) {
            return 4;
        }
        if (doc == null || doc.isBlank()) {
            return 0;
        }
        String trimmedQuery = query.strip().toLowerCase(Locale.ROOT);
        if (doc.toLowerCase(Locale.ROOT).contains(trimmedQuery)) {
            return 4;
        }
        String qNorm = fold(query);
        if (qNorm.isEmpty()) {
            return 0;
        }
        String dNorm = fold(doc);
        return matchFolded(dNorm, qNorm);
    }

    public static boolean matches(String doc, String query) {
        return matchTier(doc, query) > 0;
    }

    public static int matchFolded(String dNorm, String qNorm) {
        if (qNorm == null || qNorm.isEmpty()) {
            return 3;
        }
        if (dNorm == null || dNorm.isEmpty()) {
            return 0;
        }
        if (dNorm.contains(qNorm)) {
            return 3;
        }

        String dCompact = compact(dNorm);
        String qCompact = compact(qNorm);
        if (qCompact.length() >= 3 && dCompact.contains(qCompact)) {
            return 3;
        }

        String[] qTokens = WHITESPACE.split(qNorm);
        String[] dTokens = WHITESPACE.split(dNorm);
        if (qTokens.length == 0) {
            return 3;
        }
        if (dTokens.length == 0) {
            return 0;
        }

        Set<String> dTokenSet = new LinkedHashSet<>();
        Collections.addAll(dTokenSet, dTokens);

        int overallTier = 3;
        for (int qi = 0; qi < qTokens.length; qi++) {
            String qt = qTokens[qi];
            int qlen = qt.length();
            if (qlen == 0) {
                continue;
            }

            int tokTier = 0;
            if (qlen <= 2) {
                if (dTokenSet.contains(qt)) {
                    tokTier = 3;
                } else if (qi + 1 < qTokens.length
                        && (qt.length() + qTokens[qi + 1].length()) >= 3
                        && dCompact.contains(qt + qTokens[qi + 1])) {
                    tokTier = 3;
                } else if (qi > 0
                        && (qTokens[qi - 1].length() + qt.length()) >= 3
                        && dCompact.contains(qTokens[qi - 1] + qt)) {
                    tokTier = 3;
                }
            } else if (qlen == 3) {
                if (dNorm.contains(qt)) {
                    tokTier = 3;
                }
            } else {
                if (dNorm.contains(qt) || dCompact.contains(qt)) {
                    tokTier = 3;
                }
            }

            if (tokTier == 0 && !containsDigit(qt)) {
                tokTier = fuzzyTokenTier(qt, dTokens, dTokenSet);
            }

            if (tokTier == 0) {
                return 0;
            }
            if (tokTier < overallTier) {
                overallTier = tokTier;
            }
        }
        return overallTier;
    }

    private static int fuzzyTokenTier(String qt, String[] dTokens, Set<String> dTokenSet) {
        int qlen = qt.length();
        if (qlen == 2) {
            String rev = "" + qt.charAt(1) + qt.charAt(0);
            if (!rev.equals(qt) && dTokenSet.contains(rev)) {
                return 2;
            }
            return 0;
        }
        if (qlen == 3) {
            String swapLeft = "" + qt.charAt(1) + qt.charAt(0) + qt.charAt(2);
            String swapRight = "" + qt.charAt(0) + qt.charAt(2) + qt.charAt(1);
            if (dTokenSet.contains(swapLeft) || dTokenSet.contains(swapRight)) {
                return 2;
            }
            return 0;
        }
        if (qlen < 4) {
            return 0;
        }

        int maxDist = qlen >= 8 ? 2 : 1;
        int bestTier = 0;

        for (int di = 0; di < dTokens.length; di++) {
            String dt = dTokens[di];
            int dlen = dt.length();

            if (Math.abs(dlen - qlen) <= maxDist) {
                int dist = damerauWithin(qt, dt, maxDist);
                if (dist <= 1) {
                    return 2;
                } else if (dist <= maxDist && bestTier < 1) {
                    bestTier = 1;
                }
            } else if (qlen >= 5 && dlen > qlen + 1) {
                int dist = damerauWithin(qt, dt.substring(0, qlen), 1);
                if (dist <= 1) {
                    return 2;
                }
            }

            if (di + 1 < dTokens.length) {
                String cand2 = dt + dTokens[di + 1];
                if (Math.abs(cand2.length() - qlen) <= maxDist) {
                    int dist = damerauWithin(qt, cand2, maxDist);
                    if (dist <= 1) {
                        return 2;
                    } else if (dist <= maxDist && bestTier < 1) {
                        bestTier = 1;
                    }
                }
            }

            if (di + 2 < dTokens.length && qlen >= 6) {
                String cand3 = dt + dTokens[di + 1] + dTokens[di + 2];
                if (Math.abs(cand3.length() - qlen) <= maxDist) {
                    int dist = damerauWithin(qt, cand3, maxDist);
                    if (dist <= 1) {
                        return 2;
                    } else if (dist <= maxDist && bestTier < 1) {
                        bestTier = 1;
                    }
                }
            }
        }
        return bestTier;
    }

    /**
     * Pre-tokenized profile for post-to-post fuzzy suggestion scoring (non-AI text suggestions).
     */
    public record SuggestionProfile(
            String unicodeText,
            String foldedText,
            String compactFolded,
            List<String> unicodeTokens,
            List<String> foldedTokens,
            Set<String> unicodeTokenSet,
            Set<String> foldedTokenSet,
            String[] rawFoldedWords
    ) {
        public boolean isEmpty() {
            return unicodeText.isEmpty();
        }
    }

    public static SuggestionProfile buildSuggestionProfile(
            String raw,
            Set<String> unicodeStopWords,
            Set<String> asciiStopWords
    ) {
        String unicodeText = normalizeUnicode(raw);
        if (unicodeText.isEmpty()) {
            return new SuggestionProfile("", "", "", List.of(), List.of(), Set.of(), Set.of(), new String[0]);
        }
        String foldedText = fold(unicodeText);
        String compactFolded = compact(foldedText);
        String[] rawFoldedWords = foldedText.isEmpty() ? new String[0] : WHITESPACE.split(foldedText);

        List<String> unicodeTokens = new ArrayList<>();
        List<String> foldedTokens = new ArrayList<>();
        Set<String> unicodeSet = new LinkedHashSet<>();
        Set<String> foldedSet = new LinkedHashSet<>();

        for (String tok : WHITESPACE.split(unicodeText)) {
            if (tok.isEmpty()) {
                continue;
            }
            String folded = fold(tok);
            boolean hasAccent = !tok.equals(folded);
            if (unicodeStopWords != null && unicodeStopWords.contains(tok)) {
                continue;
            }
            if (!hasAccent && asciiStopWords != null && asciiStopWords.contains(folded)) {
                continue;
            }
            if (tok.length() >= 2 || hasAccent || isSingleCjkOrIdeograph(tok)) {
                if (unicodeSet.add(tok)) {
                    unicodeTokens.add(tok);
                }
                if (!folded.isEmpty()) {
                    foldedSet.add(folded);
                    foldedTokens.add(folded);
                }
            }
        }
        return new SuggestionProfile(
                unicodeText,
                foldedText,
                compactFolded,
                unicodeTokens,
                foldedTokens,
                unicodeSet,
                foldedSet,
                rawFoldedWords
        );
    }

    /**
     * Computes fuzzy text overlap score (0..maxPoints) between a LOST post field and a FOUND post field.
     * Supports exact Unicode, unaccented Vietnamese, bidirectional spaceless compounds, unaccented substrings,
     * order-independent multi-word matching, and Damerau-Levenshtein typos & character transpositions.
     */
    public static int scoreSuggestionOverlap(SuggestionProfile src, SuggestionProfile cand, int maxPoints) {
        if (src == null || cand == null || src.isEmpty() || cand.isEmpty() || maxPoints <= 0) {
            return 0;
        }
        if (src.unicodeText().equals(cand.unicodeText())) {
            return maxPoints;
        }
        if (!src.foldedText().isEmpty() && src.foldedText().equals(cand.foldedText())) {
            return (int) Math.round(maxPoints * 0.85);
        }
        if (src.compactFolded().length() >= 3 && src.compactFolded().equals(cand.compactFolded())) {
            return (int) Math.round(maxPoints * 0.84);
        }

        double forwardHits = computeDirectionalHits(src, cand);
        double backwardHits = computeDirectionalHits(cand, src);

        // Handle spaced-out letters (e.g. "i r o" -> compact "iro" vs "ironman", or "v í d a" -> "vida" vs "Ví da")
        int compactBoost = computeCompactContainmentScore(src, cand, maxPoints);
        if (forwardHits <= 0.0 && backwardHits <= 0.0) {
            return compactBoost;
        }

        int srcSize = Math.max(1, src.unicodeTokens().size());
        int candSize = Math.max(1, cand.unicodeTokens().size());
        int minSize = Math.max(1, Math.min(srcSize, candSize));

        // Symmetric effective hits handles spaceless compound ("vida" = 1 token vs "ví da" = 2 tokens) fairly
        double effectiveHits = Math.max(forwardHits, backwardHits);
        double unionSize = Math.max(1.0, srcSize + candSize - effectiveHits);

        double overlap = Math.min(1.0, effectiveHits / minSize);
        double jaccard = Math.min(1.0, effectiveHits / unionSize);
        double combined = 0.68 * overlap + 0.32 * jaccard;

        int score = (int) Math.round(combined * maxPoints);

        // Boost contiguous phrase or spaceless phrase containment
        if (src.unicodeText().length() >= 4
                && (cand.unicodeText().contains(src.unicodeText()) || src.unicodeText().contains(cand.unicodeText()))) {
            score = Math.max(score, (int) Math.round(maxPoints * 0.82));
        } else if (compactBoost > 0) {
            score = Math.max(score, compactBoost);
        }

        int floor = effectiveHits >= 1.0 ? Math.min(10, maxPoints / 2) : (effectiveHits >= 0.7 ? Math.min(8, maxPoints / 2) : 4);
        return Math.min(maxPoints, Math.max(floor, score));
    }

    private static int computeCompactContainmentScore(SuggestionProfile src, SuggestionProfile cand, int maxPoints) {
        String sCompact = src.compactFolded();
        String cCompact = cand.compactFolded();
        if (sCompact.isEmpty() || cCompact.isEmpty()) {
            return 0;
        }
        if (sCompact.length() >= 4 && cCompact.contains(sCompact)) {
            return (int) Math.round(maxPoints * 0.76);
        }
        if (cCompact.length() >= 4 && sCompact.contains(cCompact)) {
            return (int) Math.round(maxPoints * 0.76);
        }
        if (sCompact.length() == 3) {
            for (String dt : cand.rawFoldedWords()) {
                if (dt.length() >= 3 && dt.startsWith(sCompact)) {
                    return (int) Math.round(maxPoints * 0.75);
                }
            }
            if (cCompact.startsWith(sCompact)) {
                return (int) Math.round(maxPoints * 0.75);
            }
        }
        if (cCompact.length() == 3) {
            for (String dt : src.rawFoldedWords()) {
                if (dt.length() >= 3 && dt.startsWith(cCompact)) {
                    return (int) Math.round(maxPoints * 0.75);
                }
            }
            if (sCompact.startsWith(cCompact)) {
                return (int) Math.round(maxPoints * 0.75);
            }
        }
        return 0;
    }

    private static double computeDirectionalHits(SuggestionProfile from, SuggestionProfile to) {
        List<String> uTokens = from.unicodeTokens();
        if (uTokens.isEmpty()) {
            return 0.0;
        }

        double weightedHits = 0.0;
        for (int i = 0; i < uTokens.size(); i++) {
            String uTok = uTokens.get(i);
            String folded = fold(uTok);

            // 1. Exact accented Unicode token or substring (>= 4 chars)
            if (to.unicodeTokenSet().contains(uTok)
                    || (uTok.length() >= 4 && to.unicodeText().contains(uTok))) {
                weightedHits += 1.0;
                continue;
            }

            if (folded.isEmpty()) {
                continue;
            }

            // 2. Unaccented exact token match (guard short 2-3 char accented words with different Vietnamese tones, e.g. "ví" vs "vỉ")
            boolean srcUnaccented = uTok.equals(folded);
            boolean candHasUnaccentedSame = to.unicodeTokenSet().contains(folded);
            if ((srcUnaccented || candHasUnaccentedSame || folded.length() >= 4)
                    && to.foldedTokenSet().contains(folded)) {
                weightedHits += (srcUnaccented || candHasUnaccentedSame) ? 0.76 : 0.55;
                continue;
            }

            // 3. Spaceless compound, unaccented substring (>= 4 chars), and 3-char word-prefix match ("iro" -> "ironman")
            if (folded.length() >= 4 && (to.foldedText().contains(folded) || to.compactFolded().contains(folded))) {
                weightedHits += 0.80;
                continue;
            }
            if (folded.length() == 3) {
                boolean prefixMatched = false;
                for (String dt : to.rawFoldedWords()) {
                    if (dt.length() >= 4 && dt.startsWith(folded)) {
                        prefixMatched = true;
                        break;
                    }
                }
                if (prefixMatched) {
                    weightedHits += 0.78;
                    continue;
                }
            }
            if (folded.length() <= 3 && i + 1 < uTokens.size()) {
                String nextFolded = fold(uTokens.get(i + 1));
                String pair = folded + nextFolded;
                if (pair.length() >= 4 && to.foldedTokenSet().contains(pair)) {
                    weightedHits += 0.82;
                    continue;
                }
            }
            if (folded.length() <= 3 && i > 0) {
                String prevFolded = fold(uTokens.get(i - 1));
                String pair = prevFolded + folded;
                if (pair.length() >= 4 && to.foldedTokenSet().contains(pair)) {
                    weightedHits += 0.82;
                    continue;
                }
            }

            // 4. Typo & adjacent character transposition via Damerau-Levenshtein (never on digit tokens)
            if (!containsDigit(folded)) {
                int fuzzyTier = fuzzyTokenTier(folded, to.rawFoldedWords(), to.foldedTokenSet());
                if (fuzzyTier == 2) {
                    weightedHits += 0.76;
                } else if (fuzzyTier == 1) {
                    weightedHits += 0.62;
                }
            }
        }
        return weightedHits;
    }

    private static boolean isSingleCjkOrIdeograph(String token) {
        if (token.codePointCount(0, token.length()) != 1) {
            return false;
        }
        int cp = token.codePointAt(0);
        Character.UnicodeScript script = Character.UnicodeScript.of(cp);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL;
    }
}
