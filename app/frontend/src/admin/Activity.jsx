import React, { useEffect, useState } from 'react';
import { request } from '../api';
import { METHODS } from '../storefront/Display';
import { Dialog, Empty, OrderStatus, Pager, Pill, money, stamp } from './Controls';

// The server returns one extra row to signal the next page.
const pageSize = 50;
const issueLabels = { DONE: '발급 완료', NEW: '발급 대기', FAILED: '발급 실패' };
const actionLabels = {
    PRODUCT_CREATE: '상품 등록', PRODUCT_EDIT: '상품 수정', PRODUCT_REMOVE: '상품 제거',
    INVENTORY_ADJUST: '재고 조정', CUSTOMER_SUSPENDED: '구매 제한', CUSTOMER_REACTIVATED: '구매 제한 해제',
    MOVIE_CREATED: '작품 등록', MOVIE_UPDATED: '작품 수정', MOVIE_ARCHIVED: '작품 보관',
    SCREENING_CREATED: '회차 등록', SCREENING_UPDATED: '회차 수정', SCREENING_CLOSED: '회차 마감'
};
const saleLabels = { ACTIVE: '판매 중', PAUSED: '판매 중지', REMOVED: '제거됨' };
const paymentLabel = row => METHODS[row.paymentMethod] ?? (row.status === 'PAID' ? '수단 미기록' : '—');

function IssueStatus({ value }) {
    if (!value) return <span className="muted">—</span>;
    const tone = value === 'DONE' ? 'green' : value === 'FAILED' ? 'red' : 'amber';
    return <Pill tone={tone}>{issueLabels[value] ?? value}</Pill>;
}

function parseDetails(details) {
    if (!details?.trimStart().startsWith('{')) return null;
    try { return JSON.parse(details); }
    catch { return null; }
}

function AuditSummary({ row }) {
    const change = parseDetails(row.details);
    if (!change) return row.details || '—';
    const { before, after, reason } = change;
    if (!before || !after) return <>
        <strong>{change.name ?? '세부 기록'}</strong>
        <small>{[saleLabels[change.status], change.unitPrice != null && money(change.unitPrice),
            change.totalQty != null && '재고 ' + change.totalQty + '개'].filter(Boolean).join(' · ')}</small>
    </>;

    const differences = [];
    if (before.name !== after.name) differences.push('이전 이름 ' + before.name);
    if (before.status !== after.status) differences.push(saleLabels[before.status] + ' → ' + saleLabels[after.status]);
    if (before.unitPrice !== after.unitPrice) differences.push(money(before.unitPrice) + ' → ' + money(after.unitPrice));
    if (before.totalQty !== after.totalQty) differences.push('재고 ' + before.totalQty + '개 → ' + after.totalQty + '개');
    if (before.maxPerOrder !== after.maxPerOrder) differences.push('주문 한도 ' + before.maxPerOrder + '개 → ' + after.maxPerOrder + '개');
    if (before.description !== after.description) differences.push('설명 수정');
    if (reason) differences.push('사유 ' + reason);
    return <><strong>{after.name}</strong><small>{differences.join(' · ')}</small></>;
}

function AuditDetail({ row, close }) {
    const parsed = parseDetails(row.details);
    return <Dialog title="변경 기록 상세" close={close}>
        <div className="ops-row"><strong>{actionLabels[row.action] ?? row.action}</strong>
            <span className="muted">{row.actor} · {stamp(row.occurredAt)}</span></div>
        <p>대상 ID</p><pre>{row.target}</pre>
        <h3>원본 기록</h3>
        <pre>{parsed ? JSON.stringify(parsed, null, 2) : row.details}</pre>
    </Dialog>;
}

function OrderDetail({ row, close, cinema }) {
    return <Dialog title="주문 상세" close={close}>
        <div className="ops-row">
            <strong>{row.username ?? '주문자 정보 없음'}</strong>
            <div className="ops-cluster"><OrderStatus status={row.status}/><IssueStatus value={row.issueStatus}/></div>
        </div>
        <p>{row.title} · {row.name} · {row.quantity}{cinema ? '매' : '개'}</p>
        <div className="ops-row"><span>주문 금액</span><strong>{money(row.amount)}</strong></div>
        <div className="ops-row"><span>결제 수단</span><span>{paymentLabel(row)}</span></div>
        <div className="ops-row"><span>주문 일시</span><span>{row.orderedAt ? stamp(row.orderedAt) : '기록 없음'}</span></div>
        <div className="ops-row"><span>결제 일시</span><span>{stamp(row.paidAt)}</span></div>
        <h3>주문 번호</h3><pre>{row.id}</pre>
        {row.outboxId && <><h3>발급 요청 번호</h3><pre>{row.outboxId}</pre></>}
    </Dialog>;
}

export default function Activity({ siteId, csrf, mode, templateKey }) {
    const [rows, setRows] = useState(null);
    const [page, setPage] = useState(0);
    const [failed, setFailed] = useState(false);
    const [refresh, setRefresh] = useState(0);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');
    const [detail, setDetail] = useState(null);
    const orders = mode === 'orders';
    const cinema = templateKey === 'cinema';
    const base = '/api/admin/sites/' + siteId;

    useEffect(() => {
        let active = true;
        setRows(null);
        setError('');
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
            if (failed && rows.length === 1 && page > 0) setPage(page - 1);
            setRefresh(value => value + 1);
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }

    const columns = orders
        ? ['주문자·주문 일시', cinema ? '영화·좌석' : '상품·이벤트', '수량', '금액·결제 수단', '결제 상태', '발급 상태', '주문 정보']
        : ['변경 일시', '운영자', '작업', '변경 내용', '원본'];
    return <section className="ops-box">
        <div className="ops-row">
            <h2>{orders ? '주문 목록' : '운영자 활동 기록'}</h2>
            {orders && <select aria-label="발급 상태" value={failed ? 'failed' : 'all'} disabled={busy} onChange={e => {
                setPage(0); setNotice(''); setFailed(e.target.value === 'failed');
            }}>
                <option value="all">전체 주문</option>
                <option value="failed">발급 실패만 보기</option>
            </select>}
        </div>
        {error && <p role="alert">{error}</p>}
        {notice && <p role="status">{notice}</p>}
        {!rows && !error && <p role="status" className="muted">목록을 불러오고 있습니다.</p>}
        {rows?.length === 0 && <Empty icon={mode} title={!orders ? '기록된 변경이 없습니다'
            : failed ? '발급에 실패한 주문이 없습니다' : '아직 주문이 없습니다'}/>}
        {rows?.length > 0 && <div className={'ops-table ops-' + mode}><table>
            <thead><tr>{columns.map(label => <th key={label}>{label}</th>)}</tr></thead>
            <tbody>{rows.slice(0, pageSize).map(row => <tr key={row.id}>
                {orders ? <>
                    <td><strong>{row.username ?? '—'}</strong><small>{stamp(row.orderedAt)}</small></td>
                    <td><strong>{cinema ? row.title : row.name}</strong><small>{cinema ? row.name : row.title}</small></td>
                    <td>{row.quantity}{cinema ? '매' : '개'}</td>
                    <td><strong>{money(row.amount)}</strong><small>{paymentLabel(row)}</small></td>
                    <td><OrderStatus status={row.status}/></td>
                    <td><div className="ops-cluster">
                        <IssueStatus value={row.issueStatus}/>
                        {row.issueStatus === 'FAILED' && <button disabled={busy} onClick={() => retry(row.outboxId)}>재처리</button>}
                    </div></td>
                </> : <>
                    <td>{stamp(row.occurredAt)}</td>
                    <td>{row.actor}</td>
                    <td><Pill tone="blue">{actionLabels[row.action] ?? row.action}</Pill></td>
                    <td><AuditSummary row={row}/></td>
                </>}
                <td><button onClick={() => setDetail(row)}>상세 보기</button></td>
            </tr>)}</tbody>
        </table></div>}
        {!busy && <Pager page={page} change={value => { setPage(value); setNotice(''); }} more={rows?.length > pageSize}/>}
        {detail && (orders ? <OrderDetail row={detail} close={() => setDetail(null)} cinema={cinema}/>
            : <AuditDetail row={detail} close={() => setDetail(null)}/>)}
    </section>;
}
