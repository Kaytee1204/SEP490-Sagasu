import { useState } from "react";
import { Link, useParams } from "react-router-dom";
import { Eye, EyeOff, SearchCheck } from "lucide-react";
import ImagePreviewGallery from "@/components/common/ImagePreviewGallery";
import SmartMatchModal from "@/features/items/components/detail/SmartMatchModal";
import TextSuggestionsPanel from "@/features/items/components/detail/TextSuggestionsPanel";
import { officeApi } from "../api/officeApi";
import { date } from "../officeUtils";
import useLoad from "../hooks/useLoad";
import ModerationDialog from "../components/ModerationDialog";
import Badge from "../components/Badge";
import Header from "../components/Header";
import Notice from "../components/Notice";
import LoadState from "../components/LoadState";
import ReceiptInfo from "../components/ReceiptInfo";
import PostAuthor from "../components/PostAuthor";
import "../Office.css";

export default function StaffPostDetail() {
  const { id } = useParams();
  const state = useLoad(() => officeApi.post(id), id);
  const [dialog, setDialog] = useState(false);
  const [showSmartMatch, setShowSmartMatch] = useState(false);
  const [message, setMessage] = useState("");
  const [showOriginal, setShowOriginal] = useState(false);
  const post = state.data;
  const hasOriginals = Boolean(post?.originalImages?.some(Boolean));
  const smartMatchPost = post
    ? {
        ...post,
        categoryName: post.category,
        locationText: post.location,
      }
    : null;
  return (
    <div className="office-page">
      <Link className="of-back" to="/admin/items">
        ← Danh sách bài đăng
      </Link>
      <Notice>{message}</Notice>
      <LoadState state={state}>
        {post && (
          <>
            <Header
              title={post.title}
              description={`${post.category} · ${date(post.createdAt)}`}
            >
              {post.postType === "LOST" && (
                <button
                  type="button"
                  className="of-button of-primary"
                  onClick={() => setShowSmartMatch(true)}
                >
                  <SearchCheck size={17} />
                  Tìm đồ vật trùng khớp (AI)
                </button>
              )}
              {["VISIBLE", "HIDDEN"].includes(post.moderationStatus) && (
                <button
                  className={`of-button ${post.moderationStatus === "HIDDEN" ? "of-primary" : "of-danger"}`}
                  onClick={() => setDialog(true)}
                >
                  {post.moderationStatus === "HIDDEN" ? (
                    <Eye size={17} />
                  ) : (
                    <EyeOff size={17} />
                  )}
                  {post.moderationStatus === "HIDDEN"
                    ? "Gỡ ẩn bài"
                    : "Ẩn bài đăng"}
                </button>
              )}
            </Header>
            <div className="of-detail-grid">
              <div>
                <section className="of-panel">
                  {hasOriginals && (
                    <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 10, marginBottom: 12 }}>
                      <span className="of-muted" style={{ margin: 0 }}>
                        {showOriginal ? "Đang xem ảnh gốc chưa che" : "Bài đăng có ảnh đã che thông tin nhạy cảm"}
                      </span>
                      <button
                        type="button"
                        className="of-button"
                        onClick={() => setShowOriginal((prev) => !prev)}
                      >
                        {showOriginal ? <EyeOff size={15} /> : <Eye size={15} />}
                        {showOriginal ? "Xem ảnh đã che" : "Xem ảnh gốc (chưa che)"}
                      </button>
                    </div>
                  )}
                  <ImagePreviewGallery className="of-gallery" title="Ảnh đồ vật"
                    images={post.images.map((url, index) => ({
                      id: index,
                      url: (showOriginal && post.originalImages?.[index]) || url,
                      name: `${showOriginal && post.originalImages?.[index] ? "Ảnh gốc" : "Ảnh đồ vật"} ${index + 1}`,
                    }))} />
                  <h2>Nội dung bài đăng</h2>
                  <p className="of-prose">{post.description}</p>
                </section>
                <ReceiptInfo receipt={post.receipt} />
                {(post.privateIdentifiers || post.receiptPrivateIdentifiers) && (
                  <section className="of-panel">
                    <h2>Đặc điểm nhận dạng riêng tư</h2>
                    <dl className="of-facts">
                      {post.receiptPrivateIdentifiers && <div><dt>Ghi trên phiếu tiếp nhận</dt><dd className="of-prose">{post.receiptPrivateIdentifiers}</dd></div>}
                      {post.privateIdentifiers && post.privateIdentifiers !== post.receiptPrivateIdentifiers && <div><dt>Ghi trên bài đăng</dt><dd className="of-prose">{post.privateIdentifiers}</dd></div>}
                    </dl>
                  </section>
                )}
              </div>
              <aside>
                <section className="of-panel">
                  <h2>Thông tin bài đăng</h2>
                  <div className="of-badges">
                    <Badge value={post.postType} />
                    <Badge value={post.moderationStatus} />
                    {post.postType === "FOUND" && <Badge value={post.status} />}
                    {post.postType === "FOUND" && <Badge value={post.custodyMode} />}
                  </div>
                  <dl className="of-facts" style={{ marginTop: 20 }}>
                    <div>
                      <dt>Người đăng</dt>
                      <dd><PostAuthor post={post} /></dd>
                    </div>
                    <div>
                      <dt>Địa điểm</dt>
                      <dd>{post.location}</dd>
                    </div>
                    <div>
                      <dt>Cập nhật</dt>
                      <dd>{date(post.updatedAt)}</dd>
                    </div>
                  </dl>
                </section>
                {post.moderationNote && (
                  <section className="of-panel">
                    <h2>Quyết định kiểm duyệt gần nhất</h2>
                    <p className="of-prose">{post.moderationNote}</p>
                    <p className="of-muted">
                      {post.moderatedBy} · {date(post.moderatedAt)}
                    </p>
                  </section>
                )}
              </aside>
            </div>
            {smartMatchPost && post.postType === "LOST" && post.status === "OPEN" && (
              <div style={{ marginTop: 20 }}>
                <TextSuggestionsPanel post={smartMatchPost} />
              </div>
            )}
            {smartMatchPost && post.postType === "LOST" && (
              <SmartMatchModal
                isOpen={showSmartMatch}
                onClose={() => setShowSmartMatch(false)}
                post={smartMatchPost}
              />
            )}
            {dialog && (
              <ModerationDialog
                post={post}
                onClose={() => setDialog(false)}
                onDone={() => {
                  setDialog(false);
                  setMessage("Đã cập nhật trạng thái hiển thị bài đăng.");
                  state.reload();
                }}
              />
            )}
          </>
        )}
      </LoadState>
    </div>
  );
}
