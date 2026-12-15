import React, { useEffect, useState } from 'react';
import { request } from '../api';

const currency = new Intl.NumberFormat('ko-KR', { style: 'currency', currency: 'KRW' });
const orderStatus = { PENDING: '결제 대기', PAID: '결제 완료', FAILED: '결제 실패', EXPIRED: '만료', CANCELLED: '취소' };

export default function CustomerManagement({ siteId, csrf }) {
    return <CustomerList key={siteId} siteId={siteId} csrf={csrf} />;
}

function CustomerList({ siteId, csrf }) {
    const path = '/api/admin/sites/' + siteId + '/customers';
    const [customers, setCustomers] = useState(null);
    const [filter, setFilter] = useState('');
    const [id, setId] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const selected = customers?.find(customer => customer.id === id);
    const visible = customers?.filter(customer => customer.username.includes(filter.trim().toLowerCase()));

    useEffect(() => {
        let active = true;
        request(path).then(data => { if (active) setCustomers(data); })
            .catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [path]);

    async function toggleStatus() {
        const suspended = !selected.suspended;
        setBusy(true);
        setError('');
        try {
            await request(path + '/' + id, { method: 'PATCH', csrf, body: { suspended } });
            setCustomers(previous => previous.map(customer => customer.id === id ? { ...customer, suspended } : customer));
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }

    return <section className="panel">
        <h2>고객 관리</h2>
        {error && <p className="error" role="alert">{error}</p>}
        {!customers && !error && <p role="status">고객을 불러오는 중입니다.</p>}
        {customers && <>
            <label>고객 검색<input value={filter} disabled={busy} placeholder="아이디로 검색"
                onChange={event => { setFilter(event.target.value); setId(''); }} /></label>
            <label>고객 선택<select value={id} disabled={busy} onChange={event => setId(event.target.value)}>
                <option value="">고객 선택</option>
                {visible.map(customer => <option key={customer.id} value={customer.id}>
                    {customer.username}{customer.suspended ? ' · 구매 제한' : ''}
                </option>)}
            </select></label>
            {visible.length === 0 && <p>해당 고객이 없습니다.</p>}
        </>}
        {selected && <>
            <p>가입일 {new Date(selected.joinedAt).toLocaleDateString('ko-KR')} · {selected.suspended ? '구매 제한 중' : '구매 가능'}</p>
            <button type="button" className="quiet" disabled={busy} onClick={toggleStatus}>
                {selected.suspended ? '구매 제한 해제' : '이 사이트의 신규 구매 제한'}
            </button>
            <CustomerOrders key={id} path={path + '/' + id + '/orders'} />
        </>}
    </section>;
}

function CustomerOrders({ path }) {
    const [orders, setOrders] = useState(null);
    const [error, setError] = useState('');
    useEffect(() => {
        let active = true;
        request(path).then(data => { if (active) setOrders(data); })
            .catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [path]);
    return <section>
        <h3>주문 내역</h3>
        {error && <p role="alert">{error}</p>}
        {!orders && !error && <p role="status">주문을 불러오는 중입니다.</p>}
        {orders?.length === 0 && <p>이 사이트의 주문이 없습니다.</p>}
        {orders?.length > 0 && <table>
            <thead><tr><th>이벤트 · 상품</th><th>수량</th><th>금액</th><th>상태</th></tr></thead>
            <tbody>{orders.map(order => <tr key={order.id}><td>{order.title} · {order.name}</td>
                <td>{order.quantity}</td><td>{currency.format(order.amount)}</td><td>{orderStatus[order.status]}</td></tr>)}</tbody>
        </table>}
    </section>;
}
