import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  ArrowUpRight,
  LoaderCircle,
  Package,
  RefreshCw,
  ZoomIn,
} from 'lucide-react';
import { getTextSuggestions } from '../../api/postApi';
import { stripPostCode, apiClient } from '@/services/apiClient';
import ImageViewer from '@/components/common/ImageViewer';

function resolveThumbUrl(url) {
  if (!url) return null;
  if (/^https?:\/\//i.test(url)) return url;
  return `${apiClient.getBaseUrl().replace(/\/api\/?$/, '')}${url.startsWith('/') ? url : `/${url}`}`;
}

function formatEventDate(value) {
  if (!value) return '';
  return new Date(value).toLocaleString('vi-VN', {
    timeZone: 'Asia/Ho_Chi_Minh',
    day: '2-digit',
    month: '2-digit',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export default function TextSuggestionsPanel({ post, highlight = false }) {
  const sectionRef = useRef(null);
  const [items, setItems] = useState([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [previewIndex, setPreviewIndex] = useState(null);

  const loadSuggestions = useCallback(async () => {
    if (!post?.id) return;
    setLoading(true);
    setError('');
    try {
      const data = await getTextSuggestions(post.id);
      setItems(Array.isArray(data) ? data : []);
    } catch (err) {
      setError(err?.message || 'Chưa thể tải danh sách bài đăng tương tự.');
    } finally {
      setLoading(false);
    }
  }, [post?.id]);

  useEffect(() => {
    loadSuggestions();
  }, [loadSuggestions]);

  useEffect(() => {
    if (highlight && !loading && items.length > 0 && sectionRef.current) {
      sectionRef.current.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    }
  }, [highlight, loading, items.length]);

  const normalizedItems = useMemo(
    () =>
      items.map((item) => ({
        ...item,
        cleanTitle: stripPostCode(item.title),
        thumbUrl: resolveThumbUrl(item.thumbnailUrl),
      })),
    [items],
  );

  const previewImages = useMemo(
    () =>
      normalizedItems
        .filter((item) => Boolean(item.thumbUrl))
        .map((item) => ({
          id: item.id,
          url: item.thumbUrl,
          name: item.cleanTitle,
        })),
    [normalizedItems],
  );

  const handleOpenImage = (postId) => {
    const idx = previewImages.findIndex((img) => img.id === postId);
    if (idx >= 0) setPreviewIndex(idx);
  };

  const isLost = post?.postType === 'LOST';
  const targetLabel = isLost ? 'đồ vật nhặt được' : 'tin báo mất đồ';
  const newerCount = normalizedItems.filter((item) => item.newer).length;

  return (
    <section
      ref={sectionRef}
      aria-label="Bài đăng tương tự"
      className={`container mt-6 rounded-2xl border bg-white p-4 shadow-xs transition sm:p-5 ${
        highlight ? 'border-teal-500 ring-2 ring-teal-100' : 'border-slate-200'
      }`}
    >
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2 border-b border-slate-100 pb-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="text-base font-bold text-slate-900">
              Bài đăng tương tự
            </h2>
            {!loading && normalizedItems.length > 0 && (
              <span className="rounded-full bg-slate-100 px-2 py-0.5 text-xs font-semibold text-slate-700">
                {normalizedItems.length}
              </span>
            )}
            {!loading && newerCount > 0 && (
              <span className="rounded-full bg-emerald-50 px-2 py-0.5 text-xs font-semibold text-emerald-700">
                +{newerCount} mới
              </span>
            )}
          </div>
          <p className="mt-0.5 text-xs text-slate-500">
            Lọc các bài {targetLabel} theo danh mục, tiêu đề và thời gian. Nhấn vào ảnh để xem nhanh.
          </p>
        </div>

        <button
          type="button"
          disabled={loading}
          onClick={loadSuggestions}
          className="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-700 transition hover:bg-slate-50 disabled:opacity-50"
        >
          <RefreshCw size={13} className={loading ? 'animate-spin' : ''} />
          Làm mới
        </button>
      </div>

      {loading && (
        <div className="flex items-center justify-center gap-2 py-6 text-sm text-slate-500">
          <LoaderCircle size={16} className="animate-spin text-teal-700" />
          <span>Đang tìm bài đăng tương tự…</span>
        </div>
      )}

      {!loading && error && (
        <div className="rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-sm text-rose-800" role="alert">
          {error}
        </div>
      )}

      {!loading && !error && normalizedItems.length === 0 && (
        <div className="rounded-xl border border-dashed border-slate-200 bg-slate-50/60 px-4 py-5 text-center">
          <p className="text-sm font-medium text-slate-700">
            Chưa có bài {targetLabel} phù hợp lúc này.
          </p>
          <p className="mt-1 text-xs text-slate-500">
            Các bài đăng mới có nội dung tương tự sẽ tự động hiển thị tại đây khi bạn xem lại bài.
          </p>
        </div>
      )}

      {!loading && !error && normalizedItems.length > 0 && (
        <div className="grid gap-3 md:grid-cols-2">
          {normalizedItems.map((item) => {
            const eventDate = formatEventDate(item.eventAt);
            const metaParts = [item.categoryName, eventDate, item.locationText].filter(Boolean);
            const reasons = Array.isArray(item.matchReasons) ? item.matchReasons : [];

            return (
              <article
                key={item.id}
                className="flex items-start gap-3 rounded-xl border border-slate-200 bg-white p-3 transition hover:border-teal-300"
              >
                {item.thumbUrl ? (
                  <button
                    type="button"
                    onClick={() => handleOpenImage(item.id)}
                    aria-label={`Xem ảnh của ${item.cleanTitle}`}
                    title="Nhấn để phóng to ảnh"
                    className="group relative h-20 w-20 shrink-0 cursor-zoom-in overflow-hidden rounded-lg border border-slate-200 bg-slate-100 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-teal-600"
                  >
                    <img
                      src={item.thumbUrl}
                      alt={item.cleanTitle}
                      className="h-full w-full object-cover transition duration-200 group-hover:scale-105"
                      loading="lazy"
                    />
                    <span className="pointer-events-none absolute right-1 bottom-1 flex h-6 w-6 items-center justify-center rounded-md bg-slate-900/65 text-white opacity-90 transition group-hover:bg-teal-700">
                      <ZoomIn size={13} aria-hidden="true" />
                    </span>
                  </button>
                ) : (
                  <div className="flex h-20 w-20 shrink-0 items-center justify-center rounded-lg border border-slate-200 bg-slate-50 text-slate-400">
                    <Package size={20} aria-hidden="true" />
                  </div>
                )}

                <div className="flex min-w-0 flex-1 flex-col gap-1.5">
                  <div className="flex items-start justify-between gap-2">
                    <Link
                      to={`/chi-tiet/${item.id}`}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="line-clamp-2 text-sm font-semibold text-slate-900 hover:text-teal-700"
                    >
                      {item.cleanTitle}
                    </Link>
                    {item.newer && (
                      <span className="shrink-0 rounded-full bg-emerald-50 px-2 py-0.5 text-[11px] font-semibold text-emerald-700">
                        Mới
                      </span>
                    )}
                  </div>

                  {metaParts.length > 0 && (
                    <p className="line-clamp-2 text-xs text-slate-500">
                      {metaParts.join(' · ')}
                    </p>
                  )}

                  <div className="mt-auto flex flex-wrap items-center justify-between gap-2 pt-1">
                    <span className="text-[11px] font-medium text-teal-700">
                      {reasons.length > 0 ? `Khớp: ${reasons.join(', ')}` : ''}
                    </span>
                    <Link
                      to={`/chi-tiet/${item.id}`}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="inline-flex items-center gap-0.5 text-xs font-semibold text-teal-700 hover:text-teal-900"
                    >
                      <span>Xem chi tiết</span>
                      <ArrowUpRight size={13} aria-hidden="true" />
                    </Link>
                  </div>
                </div>
              </article>
            );
          })}
        </div>
      )}

      {previewIndex !== null && previewImages.length > 0 && (
        <ImageViewer
          images={previewImages}
          initialIndex={previewIndex}
          title="Ảnh bài đăng tương tự"
          onClose={() => setPreviewIndex(null)}
        />
      )}
    </section>
  );
}
