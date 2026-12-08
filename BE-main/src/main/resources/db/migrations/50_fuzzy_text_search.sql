-- 50_fuzzy_text_search.sql
-- Fuzzy, diacritic-insensitive, spaceless, order-independent, and typo/transposition-tolerant text search functions.

CREATE OR REPLACE FUNCTION sagasu_fold(input text)
RETURNS text
LANGUAGE sql
IMMUTABLE PARALLEL SAFE
AS $func$
  SELECT CASE
    WHEN input IS NULL OR input = '' THEN ''
    ELSE btrim(regexp_replace(
      regexp_replace(
        normalize(
          translate(
            lower(input),
            'àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵđ',
            'aaaaaaaaaaaaaaaaaeeeeeeeeeeeiiiiiooooooooooooooooouuuuuuuuuuuyyyyyd'
          ),
          NFD
        ),
        '[\u0300-\u036f]+', '', 'g'
      ),
      '[^[:alnum:]]+', ' ', 'g'
    ))
  END
$func$;

CREATE OR REPLACE FUNCTION sagasu_damerau_within(a text, b text, max_dist integer)
RETURNS integer
LANGUAGE plpgsql
IMMUTABLE PARALLEL SAFE
AS $func$
DECLARE
    la integer;
    lb integer;
    min_len integer;
    p integer := 0;
    s integer := 0;
    ra text;
    rb text;
    prev2 integer[];
    prev1 integer[];
    curr integer[];
    i integer;
    j integer;
    cost integer;
    val integer;
    row_min integer;
    ca text;
    pa text := '';
    cb text;
    pb text;
BEGIN
    IF a IS NULL OR b IS NULL THEN
        RETURN max_dist + 1;
    END IF;
    IF a = b THEN
        RETURN 0;
    END IF;

    la := char_length(a);
    lb := char_length(b);
    IF abs(la - lb) > max_dist THEN
        RETURN max_dist + 1;
    END IF;

    min_len := LEAST(la, lb);
    WHILE p < min_len AND substr(a, p + 1, 1) = substr(b, p + 1, 1) LOOP
        p := p + 1;
    END LOOP;

    WHILE s < (min_len - p) AND substr(a, la - s, 1) = substr(b, lb - s, 1) LOOP
        s := s + 1;
    END LOOP;

    la := la - p - s;
    lb := lb - p - s;

    IF la = 0 THEN
        RETURN CASE WHEN lb <= max_dist THEN lb ELSE max_dist + 1 END;
    END IF;
    IF lb = 0 THEN
        RETURN CASE WHEN la <= max_dist THEN la ELSE max_dist + 1 END;
    END IF;

    ra := substr(a, p + 1, la);
    rb := substr(b, p + 1, lb);

    IF la = 1 AND lb = 1 THEN
        RETURN CASE WHEN 1 <= max_dist THEN 1 ELSE max_dist + 1 END;
    END IF;

    IF la = 2 AND lb = 2
       AND substr(ra, 1, 1) = substr(rb, 2, 1)
       AND substr(ra, 2, 1) = substr(rb, 1, 1) THEN
        RETURN CASE WHEN 1 <= max_dist THEN 1 ELSE max_dist + 1 END;
    END IF;

    IF max_dist <= 1 THEN
        RETURN max_dist + 1;
    END IF;

    prev1 := array_fill(0, ARRAY[lb + 1]);
    curr := array_fill(0, ARRAY[lb + 1]);
    FOR j IN 0..lb LOOP
        prev1[j + 1] := j;
    END LOOP;

    FOR i IN 1..la LOOP
        ca := substr(ra, i, 1);
        curr[1] := i;
        row_min := curr[1];
        pb := '';
        FOR j IN 1..lb LOOP
            cb := substr(rb, j, 1);
            cost := CASE WHEN ca = cb THEN 0 ELSE 1 END;
            val := LEAST(
                prev1[j + 1] + 1,
                curr[j] + 1,
                prev1[j] + cost
            );
            IF i > 1 AND j > 1 AND ca = pb AND pa = cb THEN
                val := LEAST(val, prev2[j - 1] + 1);
            END IF;
            curr[j + 1] := val;
            IF val < row_min THEN
                row_min := val;
            END IF;
            pb := cb;
        END LOOP;

        IF row_min > max_dist THEN
            RETURN max_dist + 1;
        END IF;

        prev2 := prev1;
        prev1 := curr;
        pa := ca;
    END LOOP;

    RETURN CASE WHEN prev1[lb + 1] <= max_dist THEN prev1[lb + 1] ELSE max_dist + 1 END;
END;
$func$;

CREATE OR REPLACE FUNCTION sagasu_fuzzy_folded(d_norm text, q_norm text)
RETURNS integer
LANGUAGE plpgsql
IMMUTABLE PARALLEL SAFE
AS $func$
DECLARE
    d_compact text;
    q_compact text;
    q_tokens text[];
    d_tokens text[];
    q_count integer;
    d_count integer := -1;
    overall_tier integer := 3;
    tok_tier integer;
    qt text;
    qlen integer;
    qt_rev text;
    swap1 text;
    swap2 text;
    dt text;
    dlen integer;
    cand text;
    max_dist integer;
    dist integer;
    qi integer;
    di integer;
BEGIN
    IF q_norm IS NULL OR q_norm = '' THEN
        RETURN 3;
    END IF;
    IF d_norm IS NULL OR d_norm = '' THEN
        RETURN 0;
    END IF;

    -- 1. Unaccented contiguous phrase or substring match (fast C-level strpos)
    IF strpos(d_norm, q_norm) > 0 THEN
        RETURN 3;
    END IF;

    -- 2. Bidirectional spaceless match (e.g. "vida" <-> "vi da", "thesinhvien" <-> "the sinh vien")
    d_compact := replace(d_norm, ' ', '');
    q_compact := replace(q_norm, ' ', '');
    IF char_length(q_compact) >= 3 AND strpos(d_compact, q_compact) > 0 THEN
        RETURN 3;
    END IF;

    q_tokens := string_to_array(q_norm, ' ');
    q_count := coalesce(array_length(q_tokens, 1), 0);
    IF q_count = 0 THEN
        RETURN 3;
    END IF;

    -- 3. Order-independent multi-token matching with Pigeonhole C-level prefilter & lazy d_tokens split
    FOR qi IN 1..q_count LOOP
        qt := q_tokens[qi];
        qlen := char_length(qt);
        IF qlen = 0 THEN
            CONTINUE;
        END IF;

        tok_tier := 0;

        IF qlen <= 2 THEN
            IF strpos(d_norm, qt) > 0 THEN
                IF d_count < 0 THEN
                    d_tokens := string_to_array(d_norm, ' ');
                    d_count := coalesce(array_length(d_tokens, 1), 0);
                END IF;
                IF qt = ANY(d_tokens) THEN
                    tok_tier := 3;
                END IF;
            END IF;
            IF tok_tier = 0 AND qi < q_count AND char_length(qt || q_tokens[qi + 1]) >= 3
               AND strpos(d_compact, qt || q_tokens[qi + 1]) > 0 THEN
                tok_tier := 3;
            ELSIF tok_tier = 0 AND qi > 1 AND char_length(q_tokens[qi - 1] || qt) >= 3
               AND strpos(d_compact, q_tokens[qi - 1] || qt) > 0 THEN
                tok_tier := 3;
            END IF;
        ELSIF qlen = 3 THEN
            IF strpos(d_norm, qt) > 0 THEN
                tok_tier := 3;
            END IF;
        ELSE
            IF strpos(d_norm, qt) > 0 OR strpos(d_compact, qt) > 0 THEN
                tok_tier := 3;
            END IF;
        END IF;

        -- Fuzzy typo & adjacent transposition (never applied to tokens containing digits)
        IF tok_tier = 0 AND qt !~ '[0-9]' THEN
            IF qlen = 2 THEN
                qt_rev := substr(qt, 2, 1) || substr(qt, 1, 1);
                IF qt_rev <> qt AND strpos(d_norm, qt_rev) > 0 THEN
                    IF d_count < 0 THEN
                        d_tokens := string_to_array(d_norm, ' ');
                        d_count := coalesce(array_length(d_tokens, 1), 0);
                    END IF;
                    IF qt_rev = ANY(d_tokens) THEN
                        tok_tier := 2;
                    END IF;
                END IF;
            ELSIF qlen = 3 THEN
                swap1 := substr(qt, 2, 1) || substr(qt, 1, 1) || substr(qt, 3, 1);
                swap2 := substr(qt, 1, 1) || substr(qt, 3, 1) || substr(qt, 2, 1);
                IF strpos(d_norm, swap1) > 0 OR strpos(d_norm, swap2) > 0 THEN
                    IF d_count < 0 THEN
                        d_tokens := string_to_array(d_norm, ' ');
                        d_count := coalesce(array_length(d_tokens, 1), 0);
                    END IF;
                    IF swap1 = ANY(d_tokens) OR swap2 = ANY(d_tokens) THEN
                        tok_tier := 2;
                    END IF;
                END IF;
            ELSIF qlen >= 4 THEN
                -- Pigeonhole prefilter: reject impossible rows in O(1) C-level strpos before splitting d_tokens
                IF qlen = 4 THEN
                    IF strpos(d_compact, substr(qt, 1, 2)) = 0
                       AND strpos(d_compact, substr(qt, 3, 2)) = 0
                       AND strpos(d_compact, substr(qt, 1, 1) || substr(qt, 3, 1) || substr(qt, 2, 1) || substr(qt, 4, 1)) = 0 THEN
                        RETURN 0;
                    END IF;
                ELSIF qlen = 5 THEN
                    IF strpos(d_compact, substr(qt, 1, 2)) = 0
                       AND strpos(d_compact, substr(qt, 4, 2)) = 0 THEN
                        RETURN 0;
                    END IF;
                ELSIF qlen = 6 THEN
                    IF strpos(d_compact, substr(qt, 1, 3)) = 0
                       AND strpos(d_compact, substr(qt, 4, 3)) = 0
                       AND NOT (strpos(d_compact, substr(qt, 1, 2)) > 0 AND strpos(d_compact, substr(qt, 5, 2)) > 0) THEN
                        RETURN 0;
                    END IF;
                ELSIF qlen = 7 THEN
                    IF strpos(d_compact, substr(qt, 1, 3)) = 0
                       AND strpos(d_compact, substr(qt, 5, 3)) = 0 THEN
                        RETURN 0;
                    END IF;
                ELSE
                    -- qlen >= 8, max_dist = 2: 3 disjoint 2-char blocks with gaps -> at least 1 must appear verbatim
                    IF strpos(d_compact, substr(qt, 1, 2)) = 0
                       AND strpos(d_compact, substr(qt, qlen / 2, 2)) = 0
                       AND strpos(d_compact, substr(qt, qlen - 1, 2)) = 0 THEN
                        RETURN 0;
                    END IF;
                END IF;

                IF d_count < 0 THEN
                    d_tokens := string_to_array(d_norm, ' ');
                    d_count := coalesce(array_length(d_tokens, 1), 0);
                END IF;
                IF d_count = 0 THEN
                    RETURN 0;
                END IF;

                max_dist := CASE WHEN qlen >= 8 THEN 2 ELSE 1 END;

                FOR di IN 1..d_count LOOP
                    dt := d_tokens[di];
                    dlen := char_length(dt);

                    IF abs(dlen - qlen) <= max_dist THEN
                        IF max_dist = 2
                           OR left(dt, 2) = left(qt, 2)
                           OR right(dt, 2) = right(qt, 2)
                           OR (left(dt, 1) = left(qt, 1) AND right(dt, 1) = right(qt, 1)) THEN
                            dist := sagasu_damerau_within(qt, dt, max_dist);
                            IF dist <= 1 THEN
                                tok_tier := 2;
                                EXIT;
                            ELSIF dist <= max_dist AND tok_tier < 1 THEN
                                tok_tier := 1;
                            END IF;
                        END IF;
                    ELSIF qlen >= 5 AND dlen > qlen + 1 THEN
                        cand := substr(dt, 1, qlen);
                        IF left(cand, 2) = left(qt, 2)
                           OR right(cand, 2) = right(qt, 2)
                           OR (left(cand, 1) = left(qt, 1) AND right(cand, 1) = right(qt, 1)) THEN
                            dist := sagasu_damerau_within(qt, cand, 1);
                            IF dist <= 1 THEN
                                tok_tier := 2;
                                EXIT;
                            END IF;
                        END IF;
                    END IF;

                    IF di < d_count THEN
                        cand := dt || d_tokens[di + 1];
                        IF abs(char_length(cand) - qlen) <= max_dist THEN
                            IF max_dist = 2
                               OR left(cand, 2) = left(qt, 2)
                               OR right(cand, 2) = right(qt, 2)
                               OR (left(cand, 1) = left(qt, 1) AND right(cand, 1) = right(qt, 1)) THEN
                                dist := sagasu_damerau_within(qt, cand, max_dist);
                                IF dist <= 1 THEN
                                    tok_tier := 2;
                                    EXIT;
                                ELSIF dist <= max_dist AND tok_tier < 1 THEN
                                    tok_tier := 1;
                                END IF;
                            END IF;
                        END IF;
                    END IF;

                    IF di + 1 < d_count AND qlen >= 6 THEN
                        cand := dt || d_tokens[di + 1] || d_tokens[di + 2];
                        IF abs(char_length(cand) - qlen) <= max_dist THEN
                            IF max_dist = 2
                               OR left(cand, 2) = left(qt, 2)
                               OR right(cand, 2) = right(qt, 2)
                               OR (left(cand, 1) = left(qt, 1) AND right(cand, 1) = right(qt, 1)) THEN
                                dist := sagasu_damerau_within(qt, cand, max_dist);
                                IF dist <= 1 THEN
                                    tok_tier := 2;
                                    EXIT;
                                ELSIF dist <= max_dist AND tok_tier < 1 THEN
                                    tok_tier := 1;
                                END IF;
                            END IF;
                        END IF;
                    END IF;
                END LOOP;
            END IF;
        END IF;

        IF tok_tier = 0 THEN
            RETURN 0;
        END IF;
        IF tok_tier < overall_tier THEN
            overall_tier := tok_tier;
        END IF;
    END LOOP;

    RETURN overall_tier;
END;
$func$;

-- Tier 4: exact accented/case-insensitive match
-- Tier 3: unaccented, spaceless, substring, or order-independent multi-word match
-- Tier 2: 1-edit typo or adjacent character transposition
-- Tier 1: 2-edit typo on long words (>= 8 chars)
-- Tier 0: no match
CREATE OR REPLACE FUNCTION sagasu_fuzzy_match(doc text, query text)
RETURNS integer
LANGUAGE sql
IMMUTABLE PARALLEL SAFE
AS $func$
  SELECT CASE
    WHEN query IS NULL OR btrim(query) = '' THEN 4
    WHEN doc IS NULL OR btrim(doc) = '' THEN 0
    WHEN strpos(lower(doc), lower(btrim(query))) > 0 THEN 4
    WHEN query ~ '[%_]' THEN 0
    WHEN sagasu_fold(query) = '' THEN 0
    ELSE sagasu_fuzzy_folded(sagasu_fold(doc), sagasu_fold(query))
  END
$func$;

CREATE OR REPLACE FUNCTION sagasu_match_folded(raw_doc text, folded_doc text, query text)
RETURNS integer
LANGUAGE sql
IMMUTABLE PARALLEL SAFE
AS $func$
  SELECT CASE
    WHEN query IS NULL OR btrim(query) = '' THEN 4
    WHEN (raw_doc IS NULL OR btrim(raw_doc) = '') AND (folded_doc IS NULL OR folded_doc = '') THEN 0
    WHEN raw_doc IS NOT NULL AND strpos(lower(raw_doc), lower(btrim(query))) > 0 THEN 4
    WHEN query ~ '[%_]' THEN 0
    WHEN sagasu_fold(query) = '' THEN 0
    ELSE sagasu_fuzzy_folded(coalesce(folded_doc, sagasu_fold(raw_doc)), sagasu_fold(query))
  END
$func$;

-- Fast WHERE-clause filter on pre-folded text (avoids lower(concat_ws(...)) on non-matching rows)
CREATE OR REPLACE FUNCTION sagasu_filter_folded(raw_doc text, folded_doc text, query text)
RETURNS boolean
LANGUAGE sql
IMMUTABLE PARALLEL SAFE
AS $func$
  SELECT CASE
    WHEN query IS NULL OR btrim(query) = '' THEN true
    WHEN query ~ '[%_]' THEN raw_doc IS NOT NULL AND strpos(lower(raw_doc), lower(btrim(query))) > 0
    WHEN sagasu_fold(query) = '' THEN raw_doc IS NOT NULL AND strpos(lower(raw_doc), lower(btrim(query))) > 0
    WHEN folded_doc IS NULL OR folded_doc = '' THEN false
    ELSE sagasu_fuzzy_folded(folded_doc, sagasu_fold(query)) > 0
  END
$func$;

-- Fast Phase-1 matcher (diacritic-insensitive, spaceless, substring, order-independent — NO typo loop)
CREATE OR REPLACE FUNCTION sagasu_fast_folded(d_norm text, d_compact text, q_norm text)
RETURNS boolean
LANGUAGE plpgsql
IMMUTABLE PARALLEL SAFE
AS $func$
DECLARE
    q_compact text;
    q_tokens text[];
    d_tokens text[];
    q_count integer;
    d_count integer := -1;
    qt text;
    qlen integer;
    qi integer;
    matched boolean;
BEGIN
    IF q_norm IS NULL OR q_norm = '' THEN
        RETURN true;
    END IF;
    IF d_norm IS NULL OR d_norm = '' THEN
        RETURN false;
    END IF;

    IF strpos(d_norm, q_norm) > 0 THEN
        RETURN true;
    END IF;

    q_compact := replace(q_norm, ' ', '');
    IF char_length(q_compact) >= 3 AND strpos(d_compact, q_compact) > 0 THEN
        RETURN true;
    END IF;

    IF strpos(q_norm, ' ') = 0 THEN
        RETURN false;
    END IF;

    q_tokens := string_to_array(q_norm, ' ');
    q_count := coalesce(array_length(q_tokens, 1), 0);
    FOR qi IN 1..q_count LOOP
        qt := q_tokens[qi];
        qlen := char_length(qt);
        IF qlen = 0 THEN
            CONTINUE;
        END IF;

        matched := false;
        IF qlen <= 2 THEN
            IF strpos(d_norm, qt) > 0 THEN
                IF d_count < 0 THEN
                    d_tokens := string_to_array(d_norm, ' ');
                    d_count := coalesce(array_length(d_tokens, 1), 0);
                END IF;
                IF qt = ANY(d_tokens) THEN
                    matched := true;
                END IF;
            END IF;
            IF NOT matched AND qi < q_count AND char_length(qt || q_tokens[qi + 1]) >= 3
               AND strpos(d_compact, qt || q_tokens[qi + 1]) > 0 THEN
                matched := true;
            ELSIF NOT matched AND qi > 1 AND char_length(q_tokens[qi - 1] || qt) >= 3
               AND strpos(d_compact, q_tokens[qi - 1] || qt) > 0 THEN
                matched := true;
            END IF;
        ELSIF qlen = 3 THEN
            matched := strpos(d_norm, qt) > 0;
        ELSE
            matched := strpos(d_norm, qt) > 0 OR strpos(d_compact, qt) > 0;
        END IF;

        IF NOT matched THEN
            RETURN false;
        END IF;
    END LOOP;

    RETURN true;
END;
$func$;

CREATE OR REPLACE FUNCTION sagasu_fast_filter(raw_doc text, folded_doc text, compact_doc text, query text)
RETURNS boolean
LANGUAGE sql
IMMUTABLE PARALLEL SAFE
AS $func$
  SELECT CASE
    WHEN query IS NULL OR btrim(query) = '' THEN true
    WHEN query ~ '[%_]' THEN raw_doc IS NOT NULL AND strpos(lower(raw_doc), lower(btrim(query))) > 0
    WHEN sagasu_fold(query) = '' THEN raw_doc IS NOT NULL AND strpos(lower(raw_doc), lower(btrim(query))) > 0
    WHEN folded_doc IS NULL OR folded_doc = '' THEN false
    ELSE sagasu_fast_folded(folded_doc, coalesce(compact_doc, replace(folded_doc, ' ', '')), sagasu_fold(query))
  END
$func$;

-- Stored folded & spaceless public text columns on category & post (excludes private_identifiers)
ALTER TABLE category
ADD COLUMN IF NOT EXISTS name_folded text
GENERATED ALWAYS AS (sagasu_fold(coalesce(name, ''))) STORED;

ALTER TABLE category
ADD COLUMN IF NOT EXISTS name_compact text
GENERATED ALWAYS AS (replace(sagasu_fold(coalesce(name, '')), ' ', '')) STORED;

ALTER TABLE post
ADD COLUMN IF NOT EXISTS search_folded text
GENERATED ALWAYS AS (
    sagasu_fold(coalesce(title, '') || ' ' || coalesce(description, '') || ' ' || coalesce(location_text, ''))
) STORED;

ALTER TABLE post
ADD COLUMN IF NOT EXISTS search_compact text
GENERATED ALWAYS AS (
    replace(sagasu_fold(coalesce(title, '') || ' ' || coalesce(description, '') || ' ' || coalesce(location_text, '')), ' ', '')
) STORED;

-- Optional GIN trigram indexes when pg_trgm is available (ignored gracefully if DB role lacks extension privilege)
DO $ext$
BEGIN
    CREATE EXTENSION IF NOT EXISTS pg_trgm;
    CREATE INDEX IF NOT EXISTS idx_post_search_folded_trgm ON post USING gin (search_folded gin_trgm_ops);
    CREATE INDEX IF NOT EXISTS idx_post_search_compact_trgm ON post USING gin (search_compact gin_trgm_ops);
EXCEPTION WHEN OTHERS THEN
    NULL;
END;
$ext$;
