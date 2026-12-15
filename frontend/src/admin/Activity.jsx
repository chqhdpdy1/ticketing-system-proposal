import React, { useEffect, useState } from 'react';
import { request } from '../api';

const statusLabels = { PAID: '결제 완료', PENDING: '결제 대기', FAILED: '실패', EXPIRED: '만료',
    CANCELLED: '취소', NEW: '발급 대기', DONE: '발급 완료' };
const actionLabels = {
    PRODUCT_CREATE: '상품 등록', PRODUCT_EDIT: '상품 수정', PRODUCT_REMOVE: '상품 제거',
    INVENTORY_ADJUST: '재고 조정', CUSTOMER_SUSPENDED: '구매 제한', CUSTOMER_REACTIVATED: '구매 제한 해제',
    MOVIE_CREATED: '작품 등록', MOVIE_UPDATED: '작품 수정', MOVIE_ARCHIVED: '작품 보관',
    SCREENING_CREATED: '회차 등록', SCREENING_UPDATED: '회차 수정', SCREENING_CLOSED: '회차 마감'
};

function auditDetails(row) {
    if (!row.details.startsWith('{')) return row.details;
    try {
        const change = JSON.parse(row.details);
        if (!change.before) return change.name ?? row.details;
        if (row.action === 'INVENTORY_ADJUST')
            return change.after.name + ' · ' + change.before.totalQty + ' → ' + change.after.totalQty + '개 · ' + change.reason;
        return <details><summary>{change.after.name}</summary><pre>{JSON.stringify(change, null, 2)}</pre></details>;
    } catch { return row.details; }
}

export default function Activity({ siteId, csrf, mode }) {
    const [rows, setRows] = useState(null);
    const [page, setPage] = useState(0);
    const [failed, setFailed] = useState(false);
    const [refresh, setRefresh] = useState(0);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');
    const orders = mode === 'orders';
    const base = '/api/admin/sites/' + siteId;
    useEffect(() => {
        let active = true;
        setRows(null); setError('');
        request(base + '/' + mode + '?page=' + page + (orders ? '&failedOnly=' + failed : ''))
            .then(data => { if (active) setRows(data); })
            .catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [base, mode, orders, page, failed, refresh]);

    async function retry(id) {
        setBusy(true); setError(''); setNotice('');
        try {
            await request(base + '/outbox/' + id + '/retry', { method: 'POST', csrf });
            setNotice('발급 재처리를 접수했습니다.');
            setRefresh(value => value + 1);
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }
    return <section className="panel">
        <h2>{orders ? '주문·발급' : '관리자 변경 이력'}</h2>
        <div className="admin-actions">
            {orders && <label><input type="checkbox" checked={failed} onChange={event => {
                setPage(0); setFailed(event.target.checked);
            }} /> 발급 실패만 보기</label>}
            <button type="button" onClick={() => setRefresh(value => value + 1)}>새로 고침</button>
        </div>
        {error && <p role="alert">{error}</p>}
        {notice && <p role="status">{notice}</p>}
        {!rows && !error && <p>불러오는 중입니다.</p>}
        {rows?.length === 0 && <p>{orders ? '해당 주문이 없습니다.' : '기록된 변경이 없습니다.'}</p>}
        {rows?.length > 0 && <div className="admin-table"><table>
            <thead><tr>{(orders ? ['주문 번호', '판매 항목', '수량·금액', '주문', '발급']
                : ['변경 시간', '운영자', '작업', '대상', '내용']).map(label => <th key={label}>{label}</th>)}</tr></thead>
            <tbody>{rows.slice(0,50).map(row => <tr key={row.id}>{orders ? <>
                <td>{row.id}</td><td>{row.title} · {row.name}</td>
                <td>{row.quantity}개 · {row.amount.toLocaleString()}원</td>
                <td>{statusLabels[row.status] ?? row.status}</td><td>{statusLabels[row.issueStatus] ?? '—'}
                {row.issueStatus === 'FAILED' && <button disabled={busy} onClick={() => retry(row.outboxId)}>재처리</button>}</td>
            </> : <><td>{new Date(row.occurredAt).toLocaleString('ko-KR')}</td><td>{row.actor}</td>
                <td>{actionLabels[row.action] ?? row.action}</td><td>{row.target}</td><td>{auditDetails(row)}</td></>}</tr>)}</tbody>
        </table></div>}
        {(page > 0 || rows?.length > 50) && <div className="admin-actions">
            <button disabled={page === 0} onClick={() => setPage(page - 1)}>이전</button>
            <span>{page + 1}쪽</span><button disabled={!rows || rows.length <= 50} onClick={() => setPage(page + 1)}>다음</button>
        </div>}
    </section>;
}
