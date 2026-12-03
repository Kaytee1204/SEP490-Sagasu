import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { CheckCircle2, Search, Package } from "lucide-react";
import { workflowApi } from "../api/workflowApi";
import { officeApi } from "../api/officeApi";
import useLoad from "../hooks/useLoad";
import WorkflowPageFrame from "./WorkflowPageFrame";
import Notice from "./Notice";
import IntakeEvidencePicker from "./IntakeEvidencePicker";
import IntakePostEditor from "./IntakePostEditor";
import IntakeAssetFields from "./IntakeAssetFields";
import LoadState from "./LoadState";
import ConfirmActionPopup from "@/components/common/ConfirmActionPopup";
import { preparePostUpdate, validateRequiredText } from "../officeUtils";

const emptyIntake = { locationId: "", items: "", condition: "", reconciliationNote: "", physicallyReceived: false };

export default function CounterIntakeContent({ onClose, onDone }) {
  const [query, setQuery] = useState("");
  const [people, setPeople] = useState([]);
  const [searching, setSearching] = useState(false);
  const [searchError, setSearchError] = useState("");
  const [person, setPerson] = useState(null);
  const [post, setPost] = useState(null);
  const [postDraft, setPostDraft] = useState(null);
  const [publicImages, setPublicImages] = useState([]);
  const [processingPublic, setProcessingPublic] = useState(false);
  const [form, setForm] = useState(emptyIntake);
  const [files,setFiles] = useState([]);
  const [saving, setBusy] = useState(false);
  const [imagesProcessing, setImagesProcessing] = useState(false);
  const busy = saving || imagesProcessing || processingPublic;
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [error, setError] = useState("");
  const [receiptId, setReceiptId] = useState(null);
  const posts = useLoad(() => person ? workflowApi.counterPosts(person.id) : Promise.resolve([]), person?.id);
  const locations = useLoad(() => officeApi.locations(), "counter-locations");
  useEffect(() => {
    let active = true;
    if (person || query.trim().length < 2) return;
    const timer = setTimeout(() => {
      workflowApi.counterPeople(query.trim()).then(result => { if (active) setPeople(result); })
        .catch(failure => { if (active) setSearchError(failure.message); })
        .finally(() => { if (active) setSearching(false); });
    }, 300);
    return () => { active = false; clearTimeout(timer); };
  }, [query, person]);
  function search(value) { setQuery(value); setPeople([]); setSearchError(""); setSearching(value.trim().length >= 2); }
  const change = (key, value) => setForm(old => ({ ...old, [key]: value }));
  function selectPost(nextPost) {
    setPost(nextPost);
    setPostDraft(nextPost ? preparePostUpdate(nextPost.post) : null);
    setPublicImages([]);
    setForm(emptyIntake);
    setFiles([]);
    setError("");
    setConfirmOpen(false);
  }
  const tooManyPublicImages = postDraft && postDraft.keptImageIds.length + publicImages.length > 5;
  function handleFormSubmit(e) {
    e.preventDefault(); if (busy || !files.length || !form.physicallyReceived || tooManyPublicImages) return;
    setError("");
    if (validateRequiredText(e.currentTarget)) setConfirmOpen(true);
  }
  async function executeSubmit() {
    if (busy || !files.length || tooManyPublicImages) return;
    setBusy(true); setError("");
    try {
      const id = await workflowApi.counterReceive({ ...form, locationId: Number(form.locationId), accountId: person.id, postId: post.id, postUpdate: postDraft },files,publicImages);
      setConfirmOpen(false); setReceiptId(id); onDone();
    } catch (failure) { setError(failure.message); setConfirmOpen(false); }
    finally { setBusy(false); }
  }
  const Frame=WorkflowPageFrame;
  return <Frame title="Tiếp nhận tại quầy" busy={busy} onClose={onClose} resetKey={receiptId ?? post?.id}>
    {({ guard }) => <>
    {receiptId ? <div className="of-counter-success"><CheckCircle2 size={36} /><h3>Đã tiếp nhận đồ</h3><p>Hồ sơ #{receiptId} đã được tạo. Văn phòng tiếp tục quản lý bài đăng và các yêu cầu nhận lại đồ liên quan.</p><div className="of-actions"><Link className="of-button of-primary" to={`/approver/receipts/${receiptId}`}>Xem hồ sơ tiếp nhận</Link><button className="of-button" onClick={() => guard()}>Đóng</button></div></div> : <>
      <p className="of-muted">Dành cho người mang đến đồ đã có bài đăng. Tìm người đăng, đối chiếu đồ và ghi nhận tiếp nhận tại đây.</p>
      {!person ? <div className="of-form">
        <label>Tên hoặc email người đăng<div className="of-counter-search"><Search size={18} /><input autoFocus value={query} onChange={e => search(e.target.value)} placeholder="Nhập ít nhất 2 ký tự…" autoComplete="off" /></div></label>
        <Notice error>{searchError}</Notice>
        {searching && <p role="status">Đang tìm người đăng…</p>}
        {!searching && query.trim().length >= 2 && !searchError && !people.length && <p className="of-muted">Không tìm thấy người có bài nhặt được đủ điều kiện tiếp nhận. Thử tìm bằng email để xác định đúng tài khoản.</p>}
        <div className="of-counter-options">{people.map(p => <button className="of-counter-option" key={p.id} onClick={() => { setPerson(p); setPost(null); }}><strong>{p.name}</strong><span>{p.email}</span></button>)}</div>
      </div> : <>
        <div className="of-counter-person"><div><strong>{person.name}</strong><p>{person.email}</p></div><button className="of-button" disabled={busy} onClick={() => guard(() => { setPerson(null); selectPost(null); search(query); })}>Đổi người</button></div>
        {!post ? <LoadState state={posts}><h3>Chọn bài đăng của người giao</h3>{!posts.loading && !posts.data?.length && <p>Người này không còn bài đăng đủ điều kiện tiếp nhận.</p>}<div className="of-counter-options">{posts.data?.map(p => <button className="of-counter-option of-counter-post" key={p.id} onClick={() => selectPost(p)}>{p.images[0] ? <img src={p.images[0]} alt="" /> : <Package size={32} />}<span><strong>{p.title}</strong><small>Bài #{p.id}</small></span></button>)}</div></LoadState> : <form className="of-form" onSubmit={handleFormSubmit}>
          <div className="of-intake-summary"><strong>{post.title}</strong><span>{person.name} · {person.email}</span><small>Bài #{post.id}</small></div>
          {postDraft && <IntakePostEditor post={post.post} original={post.originalPost || undefined}
            draft={postDraft} setDraft={setPostDraft} files={publicImages} setFiles={setPublicImages}
            disabled={busy} onProcessing={setProcessingPublic} />}
          <button type="button" className="of-button" disabled={busy} onClick={() => guard(() => selectPost(null))}>Chọn bài khác</button>
          <Notice error>{error || locations.error}</Notice>
          <label>Vị trí lưu kho *<select required disabled={busy || locations.loading} value={form.locationId} onChange={e => change("locationId", e.target.value)}><option value="">Chọn vị trí</option>{locations.data?.filter(l => l.active).map(l => {
            const maxSlots = l.maxSlots ?? 100;
            const usedSlots = l.usedSlots ?? 0;
            const isFull = Boolean(l.full) || usedSlots >= maxSlots;
            return <option key={l.id} value={l.id} disabled={isFull}>{l.code} · {l.name} ({usedSlots}/{maxSlots} bài){isFull ? " — Đã đầy" : ""}</option>;
          })}</select></label>
          <IntakeAssetFields items={form.items} condition={form.condition} onChange={change} disabled={busy} />
          {post.previousHandovers > 0 && <label>Đối chiếu lần giao đồ trước *<small>Bài đăng đã có biên bản giao đồ. Ghi rõ người giao lại và kết quả kiểm tra đồ thực tế.</small><textarea required maxLength={2000} disabled={busy} value={form.reconciliationNote} onChange={e => change("reconciliationNote", e.target.value)} /></label>}
          <IntakeEvidencePicker files={files} setFiles={setFiles} disabled={saving} onProcessing={setImagesProcessing} />
          <label className="of-check"><input type="checkbox" required disabled={busy} checked={form.physicallyReceived} onChange={e => change("physicallyReceived", e.target.checked)} /><span>Tôi đã đối chiếu người giao với tài khoản trên và trực tiếp nhận, kiểm tra đúng đồ vật.</span></label>
          <div className="of-actions"><button type="button" className="of-button" disabled={busy} onClick={() => guard()}>Để sau</button><button className="of-button of-primary" disabled={busy || !form.physicallyReceived || !files.length || tooManyPublicImages}>{busy ? "Đang tiếp nhận…" : "Xác nhận tiếp nhận và cập nhật bài đăng"}</button></div>
        </form>}
        <ConfirmActionPopup
          open={confirmOpen}
          variant="success"
          title="Xác nhận tiếp nhận đồ tại quầy?"
          description={`Hệ thống sẽ tạo hồ sơ tiếp nhận cho "${post?.title || ''}" và chuyển quyền quản lý bài đăng về văn phòng.`}
          confirmLabel="Xác nhận tiếp nhận"
          cancelLabel="Quay lại"
          busy={busy}
          onConfirm={executeSubmit}
          onClose={() => setConfirmOpen(false)}
        />
      </>}
    </>}
    </>}
  </Frame>;
}
