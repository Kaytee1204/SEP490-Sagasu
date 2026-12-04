import { Link } from 'react-router-dom';
import { ArrowLeft, Building2 } from 'lucide-react';

export default function PersonalOfficeHeader() {
  return <>
    <Link className="op-back" to="/claim-cua-toi?view=sent"><ArrowLeft size={16} aria-hidden="true"/> Yêu cầu nhận đồ</Link>
    <header className="op-heading"><div className="op-heading-icon"><Building2 size={24} aria-hidden="true"/></div><div><h1>Gửi đồ đến văn phòng</h1><p>Theo dõi lịch mang đồ đến và kết quả văn phòng tiếp nhận.</p></div></header>
  </>;
}
