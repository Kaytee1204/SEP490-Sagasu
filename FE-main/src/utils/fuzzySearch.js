// FE-main/src/utils/fuzzySearch.js
// Vietnamese & multilingual fuzzy text matcher:
// - Diacritic-insensitive (including đ/Đ -> d)
// - Bidirectional spaceless matching ("vida" <-> "Ví da", "thesinhvien" <-> "Thẻ sinh viên")
// - Unaccented substring matching ("vien tang" -> "Thư viện tầng 2", "pedr" -> "Pedro")
// - Order-independent multi-word matching ("đen pedro ví" -> "Ví da nam Pedro màu đen")
// - Damerau-Levenshtein typo & adjacent character transposition ("ipohne", "pedor", "viad", "taingeh")

const DIACRITICS_RE = /[\u0300-\u036f]+/g;
const NON_ALNUM_RE = /[^\p{L}\p{N}]+/gu;
const HAS_DIGIT_RE = /\d/;

export function foldText(input) {
  if (input == null) return '';
  const str = String(input).trim();
  if (!str) return '';
  return str
    .toLowerCase()
    .replace(/[đð]/g, 'd')
    .normalize('NFD')
    .replace(DIACRITICS_RE, '')
    .replace(NON_ALNUM_RE, ' ')
    .trim()
    .replace(/\s+/g, ' ');
}

export function damerauWithin(a, b, maxDist) {
  if (!a || !b) return maxDist + 1;
  if (a === b) return 0;
  const la = a.length;
  const lb = b.length;
  if (Math.abs(la - lb) > maxDist) return maxDist + 1;

  const minLen = Math.min(la, lb);
  let p = 0;
  while (p < minLen && a.charCodeAt(p) === b.charCodeAt(p)) p += 1;
  let s = 0;
  while (s < minLen - p && a.charCodeAt(la - 1 - s) === b.charCodeAt(lb - 1 - s)) s += 1;

  const remA = la - p - s;
  const remB = lb - p - s;
  if (remA === 0) return remB <= maxDist ? remB : maxDist + 1;
  if (remB === 0) return remA <= maxDist ? remA : maxDist + 1;
  if (remA === 1 && remB === 1) return maxDist >= 1 ? 1 : maxDist + 1;
  if (
    remA === 2 &&
    remB === 2 &&
    a.charCodeAt(p) === b.charCodeAt(p + 1) &&
    a.charCodeAt(p + 1) === b.charCodeAt(p)
  ) {
    return maxDist >= 1 ? 1 : maxDist + 1;
  }
  if (maxDist <= 1) return maxDist + 1;

  const ra = a.slice(p, p + remA);
  const rb = b.slice(p, p + remB);

  let prev2 = new Array(remB + 1).fill(0);
  let prev1 = new Array(remB + 1).fill(0).map((_, idx) => idx);
  let curr = new Array(remB + 1).fill(0);

  let pa = '';
  for (let i = 1; i <= remA; i += 1) {
    const ca = ra[i - 1];
    curr[0] = i;
    let rowMin = curr[0];
    let pb = '';
    for (let j = 1; j <= remB; j += 1) {
      const cb = rb[j - 1];
      const cost = ca === cb ? 0 : 1;
      let val = Math.min(prev1[j] + 1, curr[j - 1] + 1, prev1[j - 1] + cost);
      if (i > 1 && j > 1 && ca === pb && pa === cb) {
        val = Math.min(val, prev2[j - 2] + 1);
      }
      curr[j] = val;
      if (val < rowMin) rowMin = val;
      pb = cb;
    }
    if (rowMin > maxDist) return maxDist + 1;
    const tmp = prev2;
    prev2 = prev1;
    prev1 = curr;
    curr = tmp;
    pa = ca;
  }

  return prev1[remB] <= maxDist ? prev1[remB] : maxDist + 1;
}

function fuzzyTokenTier(qt, dTokens, dTokenSet) {
  const qlen = qt.length;
  if (qlen === 2) {
    const rev = qt[1] + qt[0];
    return rev !== qt && dTokenSet.has(rev) ? 2 : 0;
  }
  if (qlen === 3) {
    const swapLeft = qt[1] + qt[0] + qt[2];
    const swapRight = qt[0] + qt[2] + qt[1];
    return dTokenSet.has(swapLeft) || dTokenSet.has(swapRight) ? 2 : 0;
  }
  if (qlen < 4) return 0;

  const maxDist = qlen >= 8 ? 2 : 1;
  let bestTier = 0;

  for (let di = 0; di < dTokens.length; di += 1) {
    const dt = dTokens[di];
    const dlen = dt.length;

    if (Math.abs(dlen - qlen) <= maxDist) {
      const dist = damerauWithin(qt, dt, maxDist);
      if (dist <= 1) return 2;
      if (dist <= maxDist && bestTier < 1) bestTier = 1;
    } else if (qlen >= 5 && dlen > qlen + 1) {
      if (damerauWithin(qt, dt.slice(0, qlen), 1) <= 1) return 2;
    }

    if (di + 1 < dTokens.length) {
      const cand2 = dt + dTokens[di + 1];
      if (Math.abs(cand2.length - qlen) <= maxDist) {
        const dist = damerauWithin(qt, cand2, maxDist);
        if (dist <= 1) return 2;
        if (dist <= maxDist && bestTier < 1) bestTier = 1;
      }
    }

    if (di + 2 < dTokens.length && qlen >= 6) {
      const cand3 = dt + dTokens[di + 1] + dTokens[di + 2];
      if (Math.abs(cand3.length - qlen) <= maxDist) {
        const dist = damerauWithin(qt, cand3, maxDist);
        if (dist <= 1) return 2;
        if (dist <= maxDist && bestTier < 1) bestTier = 1;
      }
    }
  }
  return bestTier;
}

export function fuzzyMatchTier(doc, query) {
  if (query == null || !String(query).trim()) return 4;
  if (doc == null || !String(doc).trim()) return 0;

  const rawDoc = String(doc);
  const trimmedQ = String(query).trim().toLowerCase();
  if (rawDoc.toLowerCase().includes(trimmedQ)) return 4;

  const qNorm = foldText(query);
  if (!qNorm) return 0;
  const dNorm = foldText(rawDoc);
  if (!dNorm) return 0;

  if (dNorm.includes(qNorm)) return 3;

  const dCompact = dNorm.replace(/ /g, '');
  const qCompact = qNorm.replace(/ /g, '');
  if (qCompact.length >= 3 && dCompact.includes(qCompact)) return 3;

  const qTokens = qNorm.split(' ');
  const dTokens = dNorm.split(' ');
  const dTokenSet = new Set(dTokens);

  let overallTier = 3;
  for (let qi = 0; qi < qTokens.length; qi += 1) {
    const qt = qTokens[qi];
    const qlen = qt.length;
    if (!qlen) continue;

    let tokTier = 0;
    if (qlen <= 2) {
      if (dTokenSet.has(qt)) {
        tokTier = 3;
      } else if (
        qi + 1 < qTokens.length &&
        qt.length + qTokens[qi + 1].length >= 3 &&
        dCompact.includes(qt + qTokens[qi + 1])
      ) {
        tokTier = 3;
      } else if (
        qi > 0 &&
        qTokens[qi - 1].length + qt.length >= 3 &&
        dCompact.includes(qTokens[qi - 1] + qt)
      ) {
        tokTier = 3;
      }
    } else if (qlen === 3) {
      if (dNorm.includes(qt)) tokTier = 3;
    } else if (dNorm.includes(qt) || dCompact.includes(qt)) {
      tokTier = 3;
    }

    if (tokTier === 0 && !HAS_DIGIT_RE.test(qt)) {
      tokTier = fuzzyTokenTier(qt, dTokens, dTokenSet);
    }

    if (tokTier === 0) return 0;
    if (tokTier < overallTier) overallTier = tokTier;
  }

  return overallTier;
}

export function fuzzyMatches(fieldsOrDoc, query) {
  if (query == null || !String(query).trim()) return true;
  const combined = Array.isArray(fieldsOrDoc)
    ? fieldsOrDoc.filter((v) => v != null && String(v).trim() !== '').join(' ')
    : fieldsOrDoc;
  return fuzzyMatchTier(combined, query) > 0;
}
