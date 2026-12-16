import React, { useEffect, useState } from 'react';
import { request } from '../api';
import { Dialog, Empty, OrderStatus, Pager, Pill, Search, money, stamp } from './Controls';

const pageSize = 15;

function PurchaseStatus({ suspended }) {
    return <Pill tone={suspended ? 'red' : 'green'}>{suspended ? '구매 제한' : '구매 가능'}</Pill>;
}

export default function CustomerManagement({ siteId, csrf, templateKey }) {
    const path = '/api/admin/sites/' + siteId + '/customers';
    const [customers, setCustomers] = useState(null);
    const [query, setQuery] = useState('');
    const [status, setStatus] = useState('all');
    const [page, setPage] = useState(0);
    const [selectedId, setSelectedId] = useState(null);
    const [error, setError] = useState('');

    useEffect(() => {
        let active = true;
        request(path).then(data => { if (active) setCustomers(data); })
            .catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [path]);

    if (error) return <p role="alert">{error}</p>;
    if (!customers) return <p className="muted" role="status">고객을 불러오고 있습니다.</p>;
    const keyword = query.trim().toLowerCase();
    const visible = customers.filter(customer => customer.username.toLowerCase().includes(keyword)
        && (status === 'all' || customer.suspended === (status === 'suspended')));
    const pages = Math.ceil(visible.length / pageSize);
    const current = Math.min(page, Math.max(0, pages - 1));
    const selected = customers.find(customer => customer.id === selectedId);

    return <section className="ops-box">
        <div className="ops-row">
            <h2>고객 목록 · {visible.length.toLocaleString()}명</h2>
            <div className="ops-cluster">
                <Search value={query} change={value => { setQuery(value); setPage(0); }} placeholder="아이디로 검색"/>
                <select aria-label="구매 상태" value={status} onChange={e => { setStatus(e.target.value); setPage(0); }}>
                    <option value="all">전체 상태</option>
                    <option value="active">구매 가능</option>
                    <option value="suspended">구매 제한</option>
                </select>
            </div>
        </div>
        {!customers.length ? <Empty icon="customers" title="아직 가입한 고객이 없습니다"/> :
            !visible.length ? <Empty icon="customers" title="조건에 맞는 고객이 없습니다">
                <button onClick={() => { setQuery(''); setStatus('all'); setPage(0); }}>검색 초기화</button>
            </Empty> : <div className="ops-table ops-customers"><table>
                <thead><tr><th>고객 아이디</th><th>가입 일시</th><th>구매 상태</th><th>관리</th></tr></thead>
                <tbody>{visible.slice(current * pageSize, (current + 1) * pageSize).map(customer => <tr key={customer.id}>
                    <td><strong>{customer.username}</strong></td>
                    <td>{stamp(customer.joinedAt)}</td>
                    <td><PurchaseStatus suspended={customer.suspended}/></td>
                    <td><button onClick={() => setSelectedId(customer.id)}>상세 보기</button></td>
                </tr>)}</tbody>
            </table></div>}
        <Pager page={current} change={setPage} more={current + 1 < pages} count={pages}/>
        {selected && <CustomerDetail key={selected.id} customer={selected} path={path + '/' + selected.id}
            csrf={csrf} cinema={templateKey === 'cinema'} close={() => setSelectedId(null)}
            saved={updated => setCustomers(list => list.map(c => c.id === updated.id ? updated : c))}/>}
    </section>;
}

function CustomerDetail({ customer, path, csrf, cinema, close, saved }) {
    const [confirming, setConfirming] = useState(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');
    const { username, suspended, joinedAt } = customer;
    const action = suspended ? '구매 제한 해제' : '구매 제한';

    async function changeStatus() {
        setBusy(true);
        setError('');
        try {
            await request(path, { method: 'PATCH', csrf, body: { suspended: !suspended } });
            saved({ ...customer, suspended: !suspended });
            setNotice(suspended ? '구매 제한을 해제했습니다.' : '이 사이트의 신규 구매를 제한했습니다.');
            setConfirming(false);
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }

    return <Dialog title={username + ' · 고객 상세'} close={close} busy={busy}>
        <div className="ops-row">
            <div className="ops-cluster">
                <PurchaseStatus suspended={suspended}/>
                <span className="muted">{stamp(joinedAt)} 가입</span>
            </div>
            {!confirming && <button className={suspended ? '' : 'danger'}
                onClick={() => { setConfirming(true); setNotice(''); }}>{action}</button>}
        </div>
        {confirming && <>
            <p>{suspended ? username + '님의 구매 제한을 해제할까요?' : username + '님의 신규 구매를 제한할까요?'}</p>
            <p className="muted">이 사이트의 신규 구매에만 적용되며 기존 주문은 유지됩니다.</p>
            {error && <p role="alert">{error}</p>}
            <div className="ops-form-buttons">
                <button disabled={busy} onClick={() => { setConfirming(false); setError(''); }}>취소</button>
                <button disabled={busy} className={suspended ? 'primary' : 'danger'} onClick={changeStatus}>
                    {busy ? '변경 중…' : '변경 확인'}
                </button>
            </div>
        </>}
        {notice && <p role="status">{notice}</p>}
        <CustomerOrders path={path + '/orders'} cinema={cinema}/>
    </Dialog>;
}

function CustomerOrders({ path, cinema }) {
    const [orders, setOrders] = useState(null);
    const [error, setError] = useState('');
    useEffect(() => {
        let active = true;
        request(path).then(data => { if (active) setOrders(data); })
            .catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [path]);
    return <section>
        <h3>주문 내역{orders && ' · ' + orders.length.toLocaleString() + '건'}</h3>
        {error && <p role="alert">{error}</p>}
        {!orders && !error && <p className="muted" role="status">주문을 불러오고 있습니다.</p>}
        {orders?.length === 0 && <p className="muted">이 사이트의 주문이 없습니다.</p>}
        {orders?.length > 0 && <div className="ops-table ops-history"><table>
            <thead><tr><th>{cinema ? '영화·좌석' : '상품·이벤트'}</th><th>수량</th><th>금액</th><th>결제 상태</th></tr></thead>
            <tbody>{orders.map(order => <tr key={order.id}>
                <td><strong>{cinema ? order.title : order.name}</strong><small>{cinema ? order.name : order.title}</small></td>
                <td>{order.quantity}{cinema ? '매' : '개'}</td>
                <td>{money(order.amount)}</td>
                <td><OrderStatus status={order.status}/></td>
            </tr>)}</tbody>
        </table></div>}
    </section>;
}
