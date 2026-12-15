import React, { useEffect, useRef, useState } from 'react';
import { request } from '../api';

const statusLabels = { ACTIVE: '판매 중', PAUSED: '판매 중지', REMOVED: '제거됨' };

export default function ProductManagement({ siteId, csrf, templateKey }) {
    return <SiteProducts key={siteId} siteId={siteId} csrf={csrf} templateKey={templateKey} />;
}

function SiteProducts({ siteId, csrf, templateKey }) {
    const [events, setEvents] = useState([]);
    const [eventId, setEventId] = useState('');
    const [error, setError] = useState('');
    const [creating, setCreating] = useState(false);
    const [saving, setSaving] = useState(false);
    const base = '/api/admin/sites/' + siteId;
    useEffect(() => {
        let active = true;
        request(base + '/events').then(rows => {
            if (active) {
                setEvents(rows);
                setEventId(rows[0]?.id || '');
            }
        }).catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [base]);
    return <section className="panel">
        <h2>상품·재고 관리</h2>
        {templateKey === 'goods' && <button type="button" className="quiet" disabled={saving}
            onClick={() => setCreating(value => !value)}>{creating ? '이벤트 등록 닫기' : '판매 이벤트 등록'}</button>}
        {creating && <form onSubmit={async event => {
            event.preventDefault();
            const fields = new FormData(event.currentTarget);
            setError('');
            setSaving(true);
            try {
                const created = await request(base + '/events', { method: 'POST', csrf, body: {
                    title: fields.get('title'), openAt: new Date(fields.get('openAt')).toISOString(),
                    closeAt: new Date(fields.get('closeAt')).toISOString()
                }});
                setEvents(rows => [created, ...rows]);
                setEventId(created.id);
                setCreating(false);
            } catch (failure) { setError(failure.message); }
            finally { setSaving(false); }
        }}>
            <label>이벤트 이름<input name="title" maxLength={160} required /></label>
            <label>판매 시작<input name="openAt" type="datetime-local" required /></label>
            <label>판매 종료<input name="closeAt" type="datetime-local" required /></label>
            <button className="primary" disabled={saving}>이벤트 저장</button>
        </form>}
        <label>판매 이벤트<select value={eventId} onChange={e => setEventId(e.target.value)}>
            {!events.length && <option value="">선택 가능한 이벤트 없음</option>}
            {events.map(event => <option key={event.id} value={event.id}>
                {event.title} · {new Date(event.closeAt).toLocaleString('ko-KR', {timeZone: 'Asia/Seoul'})} 마감
            </option>)}
        </select></label>
        {error && <p role="alert">{error}</p>}
        {eventId && <EventProducts key={eventId} base={base} event={events.find(row => row.id === eventId)} csrf={csrf} />}
    </section>;
}

function EventProducts({ base, event, csrf }) {
    const [rows, setRows] = useState([]);
    const [query, setQuery] = useState('');
    const [filter, setFilter] = useState('');
    const [selected, setSelected] = useState('');
    const [notice, setNotice] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const pendingKey = useRef({});
    const path = base + '/events/' + event.id + '/items';
    const seat = event.domainKey === 'cinema';
    const current = rows.find(row => row.id === selected);

    useEffect(() => {
        let active = true;
        request(path).then(data => { if (active) setRows(data.items); })
            .catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [path]);

    async function save(url, method, body, version) {
        setBusy(true);
        setNotice('');
        setError('');
        const signature = JSON.stringify([url, method, body, version]);
        if (pendingKey.current.signature !== signature) {
            pendingKey.current = {signature, key: crypto.randomUUID()};
        }
        try {
            const saved = await request(url, {method, body, version, csrf, key: pendingKey.current.key});
            const data = await request(path);
            setRows(data.items);
            setSelected(saved?.id || '');
            pendingKey.current = {};
            setNotice(method === 'DELETE' ? '상품을 제거했습니다.' : '저장했습니다.');
        } catch (failure) {
            setError(failure.message);
            if (failure.code === 'STALE_VERSION' || failure.code === 'INVENTORY_BELOW_COMMITTED' || failure.code === 'PRODUCT_REMOVED') {
                try { setRows((await request(path)).items); }
                catch (refreshFailure) { setError(failure.message + ' ' + refreshFailure.message); }
            }
        } finally { setBusy(false); }
    }
    const visible = rows.filter(row => (!filter || row.status === filter) &&
        (row.name + ' ' + row.externalRef).toLowerCase().includes(query.toLowerCase()));
    return <>
        <label>상품명·코드 검색<input type="search" value={query} onChange={e => setQuery(e.target.value)} /></label>
        <label>상태<select value={filter} onChange={e => setFilter(e.target.value)}>
            <option value="">전체</option>
            {Object.entries(statusLabels).map(([code, label]) => <option key={code} value={code}>{label}</option>)}
        </select></label>
        <button className="primary" disabled={busy} onClick={() => { setSelected('new'); setNotice(''); setError(''); }}>상품 등록</button>
        {notice && <p role="status">{notice}</p>}
        {error && <p role="alert">{error}</p>}
        <div style={{overflowX:'auto'}}><table><thead><tr>
            <th>상품</th><th>상태</th><th>총량</th><th>선점</th><th>판매</th><th>잔여</th>
        </tr></thead><tbody>{visible.map(row => <tr key={row.id}>
            <td><button className="quiet" type="button" disabled={busy} onClick={() => {
                setSelected(row.id); setNotice(''); setError('');
            }}>{row.name} · {row.externalRef}</button></td>
            <td>{statusLabels[row.status]}</td><td>{row.totalQty}</td><td>{row.heldQty}</td><td>{row.soldQty}</td><td>{row.availableQty}</td>
        </tr>)}</tbody></table></div>
        {!visible.length && <p>표시할 상품이 없습니다.</p>}
        {selected === 'new' && <ProductForm key="new" seat={seat} busy={busy} onSave={body => save(path,'POST',body)} />}
        {current && <div key={current.id + '/' + current.version}>
            <h3>{current.name} · {statusLabels[current.status]}</h3>
            {current.status !== 'REMOVED' && <>
                <ProductForm item={current} seat={seat} busy={busy} onSave={body => save(base+'/items/'+current.id,'PATCH',body)} />
                <StockForm key={current.inventoryVersion} item={current} seat={seat} busy={busy}
                    onSave={body => save(base+'/items/'+current.id+'/inventory','PUT',body)} />
                <button className="quiet" disabled={busy} onClick={() => {
                    if (window.confirm(current.name + '의 유효 선점 수량은 ' + current.heldQty + '개입니다. 상품을 제거할까요?')) {
                        save(base+'/items/'+current.id,'DELETE',undefined,current.version);
                    }
                }}>상품 제거</button>
            </>}
        </div>}
    </>;
}

function ProductForm({ item, seat, busy, onSave }) {
    return <form onSubmit={e => {
        e.preventDefault();
        const f = new FormData(e.currentTarget);
        const body = {name:f.get('name'), description:f.get('description'), unitPrice:Number(f.get('price')),
            maxPerOrder:Number(f.get('limit'))};
        if (item) Object.assign(body, {version:item.version, status:f.get('status')});
        else Object.assign(body, {externalRef:f.get('ref'), totalQty:Number(f.get('total'))});
        onSave(body);
    }}>
        <h3>{item ? '상품 정보 편집' : '새 상품 등록'}</h3>
        {!item && <label>상품 코드<input name="ref" maxLength="160" required /></label>}
        <label>상품명<input name="name" defaultValue={item?.name} maxLength="160" required /></label>
        <label>설명<input name="description" defaultValue={item?.description} maxLength="2000" /></label>
        <label>단가(원)<input type="number" name="price" min="0" max={Number.MAX_SAFE_INTEGER} defaultValue={item?.unitPrice ?? 0} required /></label>
        <label>구매 한도<input type="number" name="limit" min="1" max={seat ? 1 : 2147483647} defaultValue={item?.maxPerOrder ?? 1} required /></label>
        {!item && <label>초기 총량<input type="number" name="total" min="0" max={seat ? 1 : 2147483647} defaultValue="1" required /></label>}
        {item && <label>판매 상태<select name="status" defaultValue={item.status}>
            <option value="PAUSED">판매 중지</option><option value="ACTIVE">판매 중</option>
        </select></label>}
        <button type="submit" className="primary" disabled={busy}>{item ? '상품 정보 저장' : '판매 중지 상태로 등록'}</button>
    </form>;
}

function StockForm({ item, seat, busy, onSave }) {
    const [total, setTotal] = useState(String(item.totalQty));
    const minimum = item.heldQty + item.soldQty;
    return <form onSubmit={e => {
        e.preventDefault();
        onSave({totalQty:Number(total), reason:new FormData(e.currentTarget).get('reason'), version:item.inventoryVersion});
    }}>
        <h3>재고 조정</h3>
        <label>새 총량<input type="number" value={total} onChange={e => setTotal(e.target.value)}
            min={minimum} max={seat ? 1 : 2147483647} required /></label>
        <p>최소 총량 {minimum}개 · 변경 후 잔여 {Number(total)-minimum}개</p>
        <label>조정 사유<input name="reason" maxLength="500" required /></label>
        <button className="primary" disabled={busy}>재고 저장</button>
    </form>;
}
