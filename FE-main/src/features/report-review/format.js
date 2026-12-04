export const reportTargets = {
  POST: "Bài đăng",
  CLAIM: "Yêu cầu nhận đồ",
  MESSAGE: "Tin nhắn",
  USER: "Tài khoản",
};

export const reviewKinds = {
  GENERAL: "Vi phạm",
  HANDOVER_ISSUE: "Sự cố bàn giao",
  CLAIM_APPEAL: "Tranh chấp",
};

export const labels = {
  PRIORITY_HIGH: "Đặt ưu tiên cao",
  PRIORITY_NORMAL: "Đặt ưu tiên bình thường",
  PRIORITY_AUTO: "Ưu tiên theo nguy cơ giao nhận",
  CASE_LINK: "Liên kết vụ việc",
  CASE_UNLINK: "Tách khỏi vụ việc",
  DISPUTE_RESOLVE: "Kết luận tranh chấp",
  OPEN: "Chờ xử lý",
  IN_REVIEW: "Đang xem xét",
  RESOLVED: "Đã giải quyết",
  REJECTED: "Đã bác bỏ",
  WITHDRAWN: "Đã rút",
  GENERAL: "Báo cáo vi phạm",
  HANDOVER_ISSUE: "Sự cố bàn giao",
  CLAIM_APPEAL: "Tranh chấp kết quả nhận đồ",
  PENDING: "Chờ xử lý",
  NEEDS_INFO: "Cần bổ sung",
  APPROVED: "Đã duyệt",
  COMPLETED: "Hoàn tất",
  CANCELLED: "Đã hủy",
  CLOSED: "Đã đóng",
  DISPUTED: "Đang tranh chấp",
  WAITING_CONFIRMATION: "Chờ xác nhận",
  RETURNED: "Đã trả đồ",
  RESERVED: "Đang trao trả",
  VISIBLE: "Đang hiển thị",
  HIDDEN: "Đã ẩn",
  OFFICE: "Văn phòng",
  PERSONAL: "Người nhặt",
  P2P: "Giữa người dùng",
  ACTIVE: "Hoạt động",
  SUSPENDED: "Đình chỉ",
  DELETED: "Đã xóa",
  CONFIRMED: "Đã đồng ý",
  DECLINED: "Không thể đến",
  EXPIRED: "Hết hạn",
  SCHEDULED: "Đã hẹn",
  PASSED: "Đạt",
  FAILED: "Chưa đạt",
  RECEIVED: "Đã tiếp nhận",
  IN_STORAGE: "Đang lưu kho",
  ONLINE: "Trực tuyến",
  COUNTER: "Tại quầy",
  FOUND: "Nhặt được",
  LOST: "Thất lạc",
  USER: "Người dùng",
  APPROVER: "Staff",
  MANAGER: "Quản lý",
  ADMIN: "Quản trị viên",
  TAKE: "Nhận xử lý",
  NOTE: "Ghi chú nội bộ",
  HOLD: "Tạm dừng giao nhận",
  RELEASE: "Cho phép giao nhận",
  HIDE_POST: "Ẩn bài đăng",
  BAN_POST_7_DAYS: "Cấm đăng tin trong 7 ngày",
  BAN_CLAIM_7_DAYS: "Cấm gửi yêu cầu nhận đồ mới trong 7 ngày",
  WARN_ACCOUNT: "Cảnh báo tài khoản",
  SUSPEND_ACCOUNT: "Đình chỉ tài khoản",
  DISMISS: "Bác bỏ báo cáo",
  RESOLVE: "Giải quyết báo cáo",
  OFFICE_ISSUE_CONFIRMED: "Có vi phạm",
  OFFICE_ISSUE_DISMISSED: "Không phát hiện vi phạm",
  VIOLATION: "Kết luận có vi phạm",
  NO_VIOLATION: "Không phát hiện vi phạm",
  INSUFFICIENT_EVIDENCE: "Chưa đủ căn cứ",
  REQUEST_POST_CORRECTION: "Yêu cầu chỉnh sửa bài đăng",
  SETTLED: "Ghi nhận vấn đề đã giải quyết",
  UNSUBSTANTIATED: "Chưa đủ căn cứ xác định vi phạm",
  HANDOVER_COMPLETED: "Xác nhận đã trả đồ",
  HANDOVER_VERIFY_HOLDER: "Cần xác minh người giữ đồ",
  HANDOVER_CORRECTION: "Yêu cầu khắc phục bàn giao",
  HANDOVER_UNVERIFIED: "Đóng sự cố · Chưa xác minh được",
  HANDOVER_WITHDRAWN: "Người gửi rút báo cáo sự cố",
  HANDOVER_CONTINUE: "Tiếp tục trao trả",
  HANDOVER_RETRY: "Hủy lượt giao và hẹn giao lại",
  HANDOVER_REOPEN: "Thu hồi chấp thuận để xét lại",
  CLAIM_REJECTED: "Hủy bàn giao và mở lại xét duyệt",
  CLAIM_VIOLATION_REJECT: "Bác yêu cầu nhận đồ vi phạm",
  CLAIM_VIOLATION_BLOCK: "Bác yêu cầu và chặn gửi lại trên bài này",
  REQUEST_ITEM_RECOVERY: "Yêu cầu thu hồi món đồ",
  CONFIRM_ITEM_RECOVERY: "Xác nhận đã thu hồi món đồ",
  APPEAL_KEEP: "Giữ người đã duyệt",
  CUSTODY_CHECK: "Xác minh tình trạng món đồ",
  APPEAL_WITHDRAWN: "Người gửi đã rút tranh chấp",
  APPEAL_OFFICE_TRANSFER: "Đã kết thúc · Văn phòng tiếp nhận",
  APPEAL_INSUFFICIENT: "Giữ người đã duyệt · Chưa đủ căn cứ",
  APPEAL_REJECT_CLAIM: "Yêu cầu nhận đồ sai · Chặn gửi lại",
  APPEAL_REQUIRE_REVIEW: "Yêu cầu xét lại người nhận",
  APPEAL_WRONG_RECIPIENT: "Xác nhận duyệt nhầm người",
  APPEAL_ROUND_CLOSED: "Đã kết thúc tranh chấp của lượt duyệt cũ",
  APPEAL_REOPEN: "Thu hồi chấp thuận",
  ASK_INFORMATION: "Yêu cầu bổ sung",
  REPLY: "Nhận phản hồi",
  VIEW_CHAT: "Đọc hội thoại",
  CREATE: "Gửi báo cáo",
  SUBMIT: "Gửi yêu cầu",
  APPROVE: "Duyệt yêu cầu",
  REJECT: "Từ chối yêu cầu",
  REQUEST_INFO: "Đề nghị bổ sung",
  RESUBMIT: "Bổ sung thông tin",
  HANDOVER: "Ghi nhận bàn giao",
  CONFIRM_RECEIPT: "Xác nhận nhận đồ",
  AUTO_CLOSE: "Đóng sau trao trả",
  REPORT_ISSUE: "Báo sự cố",
  TRANSFER_OFFICE: "Văn phòng tiếp nhận",
  INVITE_CONFIRM: "Đồng ý lịch hẹn",
  INVITE_DECLINE: "Từ chối lịch hẹn",
  INVITE_EXPIRE: "Lịch hẹn hết hạn",
  OFFICE_CANCEL: "Văn phòng hủy",
  RESCHEDULE: "Hẹn lại",
};

export const officeAppealActionHelp = {
  APPEAL_KEEP: "Giữ người đã duyệt. Chỉ chặn gửi lại khi đã xác minh yêu cầu nhận đồ sai.",
  APPEAL_WRONG_RECIPIENT: "Tài sản tiếp tục lưu kho. Văn phòng xét duyệt lại sau khi mọi tranh chấp của lần duyệt này đã được xử lý.",
};

export const appealActionHelp = {
  APPEAL_KEEP: "Giữ người đã duyệt. Chỉ chặn gửi lại khi đã xác minh yêu cầu nhận đồ sai.",
  APPEAL_WRONG_RECIPIENT: "Đưa hồ sơ đã được chấp thuận về chờ xét duyệt và báo cho người nhặt xét lại các hồ sơ còn hợp lệ.",
  REQUEST_ITEM_RECOVERY: "Dùng khi món đồ đã được giao và cần lấy lại. Hệ thống gửi hướng dẫn cho người đang giữ đồ.",
  CONFIRM_ITEM_RECOVERY: "Dùng sau khi đã xác minh món đồ được lấy lại.",
};
export const date = (value) =>
  value
    ? new Date(value).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" })
    : "Chưa ghi nhận";

export function participantRoles(data, accountId) {
  const { report, caseKind, approvedContext, appeal } = data;
  const isAppeal = caseKind === "CLAIM_APPEAL";
  const roles = [];
  if (accountId === report.reporter_id) roles.push(isAppeal ? "Người gửi tranh chấp" : "Người gửi báo cáo");
  if (data.handoverSource === "OFFICE") {
    if (accountId === data.current?.receipt?.received_by_id) roles.push("Nhân viên tiếp nhận");
    if (accountId === data.current?.officeHandover?.recorded_by) roles.push("Nhân viên bàn giao");
    if (accountId === data.current?.officeHandover?.recipient_id) roles.push("Người nhận tại quầy");
  } else if (caseKind === "HANDOVER_ISSUE") {
    if (accountId === data.current?.post?.account_id) roles.push("Người giao");
    if (accountId === data.current?.claim?.claimant_id) roles.push("Người nhận đã duyệt");
  }
  if (isAppeal && accountId === approvedContext?.claim?.claimant_id) roles.push("Người được chấp thuận");
  if (isAppeal && appeal && accountId === appeal.finder_id) {
    roles.push(appeal.claim_type === "P2P" ? "Người đăng bài (người nhặt được)" : "Người đăng bài");
  }
  return roles;
}

export const verificationLabels = {
  OWNERSHIP: "Bổ sung bằng chứng sở hữu",
  DISCREPANCY: "Làm rõ chi tiết chưa khớp",
  CUSTODY: "Xác nhận đang giữ đồ",
};

export function usesVerification(data) {
  return (Array.isArray(data.verificationOptions) || data.appeal?.claim_type === "P2P") && ["OPEN", "IN_REVIEW"].includes(data.report.status);
}

export function verificationOptions(data) {
  if (data.caseKind === "HANDOVER_ISSUE") return (data.verificationOptions || []).map(option => {
    const person = data.current.participants.find(p => p.id === option.recipientId);
    const pending = data.inquiries.find(i => i.recipient_id === option.recipientId && !i.responded_at && !i.closed_at);
    const reason = !person ? "Chưa xác định người nhận" : pending ? (pending.overdue ? "Quá hạn phản hồi" : "Đang chờ phản hồi") : "";
    return { ...option, person, reason };
  });
  if (!data.appeal?.active) return [];
  const pending = new Set(data.inquiries.filter(i => !i.responded_at && !i.closed_at).map(i => i.recipient_id));
  const targets = [
    ["OWNERSHIP", data.report.reporter_id, "Người gửi tranh chấp"],
    ["DISCREPANCY", data.appeal.approved_recipient_id, "Người được chấp thuận"],
  ];
  return targets.map(([kind, id, role]) => {
    const person = data.current.participants.find(p => p.id === id);
    let reason = "";
    if (!person) reason = "Chưa xác định người nhận";
    else if (pending.has(id)) reason = "Đang chờ phản hồi";
    return { kind, person, role, reason };
  });
}

export function availableRecipients(data) {
  const waiting = new Set(data.inquiries.filter(i => !i.responded_at && !i.closed_at).map(i => i.recipient_id));
  return data.current.participants.filter(person => !waiting.has(person.id));
}

export function handoverActionLabel(action, data) {
  const reason = data.report.reason_code;
  if (action === "HANDOVER_CORRECTION") return reason === "HANDOVER_WRONG_ITEM" ? "Yêu cầu đổi đúng món" : "Yêu cầu giao bổ sung phụ kiện";
  if (action === "REQUEST_ITEM_RECOVERY" && reason === "HANDOVER_WRONG_ITEM") return "Yêu cầu trả lại món nhầm";
  if (action === "HANDOVER_COMPLETED") return reason === "HANDOVER_MISSING_ITEMS" ? "Xác nhận người nhận đã nhận đủ" : "Xác minh đã giao đúng người, đúng đồ";
  if (action === "HANDOVER_CONTINUE") return data.issuePhase === "BEFORE" ? "Tiếp tục bàn giao theo lịch hẹn" : "Để người nhận kiểm tra và xác nhận";
  if (action === "HANDOVER_RETRY") return "Ghi nhận đồ còn ở người giao · Hẹn giao lại";
  if (action === "HANDOVER_REOPEN") return "Xét lại người nhận sau khi lấy lại đồ";
  if (action === "RESOLVE") return ({
    HANDOVER_MISSING_ITEMS: "Xác nhận đã nhận đủ phụ kiện",
    HANDOVER_WRONG_ITEM: "Xác nhận người nhận đã có đúng món",
    HANDOVER_CONDITION: "Ghi kết quả đối chiếu tình trạng món đồ",
  })[reason] || "Đóng sự cố đã khắc phục";
  if (action === "DISMISS") return "Bác phản ánh theo căn cứ đã xác minh";
  return labels[action] || action;
}
