import React, { useEffect, useRef, useState } from 'react';
import { request, requestKey } from '../api';
import { Dialog, Empty, FormButtons, Glyph, Pager, Pill, Search, money, stamp } from './Controls';
import { PhotoField, Thumbnail } from './PhotoField';

const statusLabels = { ACTIVE: '판매 중', PAUSED: '판매 중지', REMOVED: '제거됨' };
const pageSize = 12;

export default function ProductManagement({ siteId, csrf, templateKey, go }) {
    const base = '/api/admin/sites/' + siteId;
    const cinema = templateKey === 'cinema';
    const [events, setEvents] = useState(null);
    const [eventId, setEventId] = useState('');
    const [error, setError] = useState('');
    const [creating, setCreating] = useState(false);
    const [saving, setSaving] = useState(false);
    useEffect(() => {
        let active = true;
        request(base + '/events').then(rows => {
            if (!active) return;
            const now = Date.now();
            const upcoming = rows.filter(row => !row.closed);
            const first = upcoming.find(row => Date.parse(row.openAt) <= now) ?? upcoming[0] ?? rows[0];
            setEvents(rows);
            setEventId(first?.id ?? '');
        }).catch(failure => { if (active) setError(failure.message); });
        return () => { active = false; };
    }, [base]);

    async function create(event) {
        event.preventDefault();
        const fields = new FormData(event.currentTarget);
        const time = key => new Date(fields.get(key) + '+09:00').toISOString();
        const openAt = time('openAt'), closeAt = time('closeAt');
        if (openAt >= closeAt) return setError('판매 종료를 시작 시각 이후로 설정하세요.');
        setError('');
        setSaving(true);
        try {
            const created = await request(base + '/events', {method:'POST', csrf,
                body:{ title:fields.get('title'), openAt, closeAt }});
            setEvents(rows => [created, ...rows]);
            setEventId(created.id);
            setCreating(false);
        } catch (failure) { setError(failure.message); }
        finally { setSaving(false); }
    }
    const close = () => { setCreating(false); setError(''); };
    if (!events) return error ? <p role="alert">{error}</p> : <p className="muted">판매 일정을 불러오는 중입니다.</p>;
    const selected = events.find(row => row.id === eventId);
    const add = <button className={selected ? '' : 'primary'} onClick={() => cinema ? go('schedule') : setCreating(true)}>
        <Glyph name={cinema ? 'schedule' : 'plus'} size={16}/>{cinema ? '상영 일정 관리' : '판매 이벤트 등록'}
    </button>;
    return <>
        <section className="ops-box">
            {selected ? <div className="ops-row ops-event">
                <label>{cinema ? '상영 회차' : '판매 이벤트'}
                    <select value={eventId} onChange={e => setEventId(e.target.value)}>
                        {events.map(row => <option key={row.id} value={row.id}>
                            {row.closed ? '[마감] ' : ''}{row.title} · {stamp(row.startsAt ?? row.closeAt)}{cinema ? ' · ' + row.auditorium : ' 마감'}
                        </option>)}
                    </select>
                </label>
                <div><h3>{cinema ? '예매 기간' : '판매 기간'}</h3>
                    <p className="muted">{stamp(selected.openAt)} ~ {stamp(selected.closeAt)}</p></div>
                {add}
            </div> : <Empty icon="schedule" title={cinema ? '등록된 상영 회차가 없습니다' : '첫 판매 이벤트를 등록하세요'}>
                <p>{cinema ? '작품과 회차를 등록하면 회차별 좌석을 관리할 수 있습니다.' : '판매할 기간을 정한 다음 상품과 수량을 등록할 수 있습니다.'}</p>
                {add}
            </Empty>}
        </section>
        {creating && <Dialog title="판매 이벤트 등록" close={close} busy={saving}>
            <form onSubmit={create}>
                <div className="ops-fields">
                    <label className="wide">이벤트 이름<input name="title" placeholder="예) 봄 한정 판매" maxLength={160} required /></label>
                    <label>판매 시작<input name="openAt" type="datetime-local" required /></label>
                    <label>판매 종료<input name="closeAt" type="datetime-local" required /></label>
                    <p className="muted wide">시작과 종료 시각은 한국 시간 기준입니다.</p>
                </div>
                {error && <p role="alert">{error}</p>}
                <FormButtons close={close} busy={saving} label="이벤트 저장"/>
            </form>
        </Dialog>}
        {selected && <EventProducts key={eventId} base={base} event={selected} csrf={csrf}/>}
    </>;
}

function EventProducts({ base, event, csrf }) {
    const [rows, setRows] = useState(null);
    const [query, setQuery] = useState('');
    const [filter, setFilter] = useState('');
    const [page, setPage] = useState(0);
    const [edit, setEdit] = useState(null);
    const [notice, setNotice] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const pendingKey = useRef({});
    const path = base + '/events/' + event.id + '/items';
    const seat = event.domainKey === 'cinema';
    const unit = seat ? '좌석' : '상품';
    const start = (mode, item) => { setError(''); setNotice(''); setEdit({mode,item}); };
    const close = () => { setEdit(null); setError(''); };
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
        try {
            const signature = JSON.stringify([url, method, body, version]);
            if (pendingKey.current.signature !== signature) {
                pendingKey.current = {signature, key: requestKey()};
            }
            await request(url, {method, body, version, csrf, key: pendingKey.current.key});
            const data = await request(path);
            setRows(data.items);
            setEdit(null);
            if (method === 'POST') { setFilter(''); setQuery(''); setPage(0); }
            pendingKey.current = {};
            setNotice(method === 'DELETE' ? unit + ' 제거가 완료되었습니다.' : method === 'POST' ? '판매 중지 상태로 등록했습니다. 수정에서 판매를 시작하세요.' : '저장했습니다.');
        } catch (failure) {
            setError(failure.message);
            if (failure.code === 'STALE_VERSION' || failure.code === 'INVENTORY_BELOW_COMMITTED' || failure.code === 'PRODUCT_REMOVED') {
                try {
                    setRows((await request(path)).items);
                    setEdit(null);
                    pendingKey.current = {};
                }
                catch (refreshFailure) { setError(failure.message + ' ' + refreshFailure.message); }
            }
        } finally { setBusy(false); }
    }

    if (!rows) return error ? <p role="alert">{error}</p> : <p className="muted">재고를 불러오는 중입니다.</p>;
    const visible = rows.filter(row => (!filter || row.status === filter) &&
        (row.name + ' ' + row.externalRef).toLowerCase().includes(query.trim().toLowerCase()));
    const pages = Math.ceil(visible.length / pageSize);
    const current = Math.max(0, Math.min(page, pages - 1));
    const inventory = rows.filter(row => row.status !== 'REMOVED');
    const sum = key => inventory.reduce((total, item) => total + item[key], 0).toLocaleString();
    const item = edit?.item;
    const url = base + '/items/' + item?.id;
    const heading = {new:unit + ' 등록', edit:unit + ' 수정', stock:'재고 조정', remove:unit + ' 제거'};
    return <section className="ops-box">
        <div className="ops-row">
            <h2>{unit} 목록 <span className="ops-count">{visible.length}</span></h2>
            <button className="primary" onClick={() => start('new')}><Glyph name="plus" size={17}/>{unit} 등록</button>
        </div>
        {notice && <p role="status">{notice}</p>}
        {!edit && error && <p role="alert">{error}</p>}
        {rows.length ? <>
            <div className="ops-inventory">
                {[['전체','totalQty'],['선점','heldQty'],['판매','soldQty'],['잔여','availableQty']].map(([label,key]) =>
                    <span key={key}>{label} <b>{sum(key)}</b></span>)}
            </div>
            <div className="ops-cluster">
                <Search value={query} change={value => {setQuery(value); setPage(0);}} placeholder={unit + '명 또는 코드 검색'}/>
                <select aria-label="판매 상태" value={filter} onChange={e => { setFilter(e.target.value); setPage(0); }}>
                    <option value="">전체 상태</option>
                    {Object.entries(statusLabels).map(([code, label]) => <option key={code} value={code}>{label}</option>)}
                </select>
            </div>
            {visible.length ? <div className="ops-table ops-products"><table>
                <thead><tr><th>{unit}명 · 코드</th><th>상태</th><th>단가</th><th>총량</th><th>선점</th><th>판매</th><th>잔여</th><th>관리</th></tr></thead>
                <tbody>{visible.slice(current * pageSize, (current+1) * pageSize).map(row => <tr key={row.id}>
                    <td><div className="ops-product-name">
                        {!seat && <Thumbnail src={row.imageUrl}/>}
                        <div><strong>{row.name}</strong>{row.name !== row.externalRef && <small>{row.externalRef}</small>}</div>
                    </div></td>
                    <td><Pill tone={row.status === 'ACTIVE' ? 'green' : row.status === 'PAUSED' ? 'amber' : 'gray'}>{statusLabels[row.status]}</Pill></td>
                    <td>{money(row.unitPrice)}</td>
                    {['totalQty','heldQty','soldQty','availableQty'].map((key,i) =>
                        <td key={key} data-label={['총량','선점','판매','잔여'][i]}>{row[key]}</td>)}
                    <td>{row.status !== 'REMOVED' ? <div className="ops-cluster">
                        <button onClick={() => start('edit',row)}>수정</button>
                        <button onClick={() => start('stock',row)}>재고 조정</button>
                    </div> : '—'}</td>
                </tr>)}</tbody>
            </table></div> : <Empty icon="search" title="조건에 맞는 항목이 없습니다"/>}
            <Pager page={current} count={pages} change={setPage} more={current+1 < pages}/>
        </> : <Empty icon="products" title={'등록된 ' + (seat ? '좌석이' : '상품이') + ' 없습니다'}>
            <p>등록 후 수정에서 판매 상태를 ‘판매 중’으로 변경하세요.</p>
        </Empty>}
        {edit && <Dialog title={heading[edit.mode]} close={close} busy={busy}>
            {error && <p role="alert">{error}</p>}
            {edit.mode === 'remove' ? <>
                <p><b>{item.name}</b> 항목을 제거할까요? 현재 선점 수량은 {item.heldQty}개입니다.</p>
                <div className="ops-form-buttons">
                    <button disabled={busy} onClick={() => start('edit',item)}>돌아가기</button>
                    <button className="danger" disabled={busy} onClick={() => save(url,'DELETE',undefined,item.version)}>제거 확인</button>
                </div>
            </> : edit.mode === 'stock' ?
                <StockForm item={item} seat={seat} busy={busy} close={close} onSave={body => save(url+'/inventory','PUT',body)}/> :
                <ProductForm item={item} seat={seat} busy={busy} close={close} unit={unit} remove={() => start('remove',item)}
                    onSave={body => item ? save(url,'PATCH',body) : save(path,'POST',body)}/>}
        </Dialog>}
    </section>;
}

function ProductForm({ item, seat, busy, unit, close, remove, onSave }) {
    const [photo, setPhoto] = useState({});
    const photoBlocked = photo.pending || !!photo.error;
    return <form onSubmit={e => {
        e.preventDefault();
        if (busy || photoBlocked) return;
        const f = new FormData(e.currentTarget);
        const body = {name:f.get('name'), description:f.get('description'), unitPrice:Number(f.get('price')),
            maxPerOrder:Number(f.get('limit'))};
        // Omitting this field preserves the existing photo. Only an explicit removal sends ''.
        if (!seat && photo.value !== undefined) body.imageDataUrl = photo.value;
        if (item) Object.assign(body, {version:item.version, status:f.get('status')});
        else Object.assign(body, {externalRef:f.get('ref'), totalQty:Number(f.get('total'))});
        onSave(body);
    }}>
        <div className="ops-fields">
        {!seat && <PhotoField label="상품 사진" original={item?.imageUrl} photo={photo} change={setPhoto} busy={busy}/>}
        <label>{unit} 코드<input name="ref" maxLength="160" defaultValue={item?.externalRef} disabled={!!item} required /></label>
        <label>{unit}명<input name="name" defaultValue={item?.name} maxLength="160" required /></label>
        <label className="wide">설명<input name="description" defaultValue={item?.description} maxLength="2000" /></label>
        <label>단가(원)<input type="number" name="price" min="0" max={Number.MAX_SAFE_INTEGER} defaultValue={item?.unitPrice ?? 0} required /></label>
        <label>주문당 구매 한도<input type="number" name="limit" min="1" max={seat ? 1 : 2147483647} defaultValue={item?.maxPerOrder ?? 1} required /></label>
        {!item && <label>초기 총량<input type="number" name="total" min="0" max={seat ? 1 : 2147483647} defaultValue="1" required /></label>}
        {item && <label>판매 상태<select name="status" defaultValue={item.status}>
            <option value="PAUSED">판매 중지</option><option value="ACTIVE">판매 중</option>
        </select></label>}
        {!item && <p className="muted wide">판매 중지 상태로 등록됩니다. 정보를 확인한 뒤 수정에서 판매를 시작하세요.</p>}
        </div>
        <FormButtons busy={busy} disabled={photoBlocked} close={close} label={unit + (item ? ' 정보 저장' : ' 등록')}>
            {item && <button type="button" className="danger" disabled={busy} onClick={remove}>{unit} 제거</button>}
        </FormButtons>
    </form>;
}

function StockForm({ item, seat, busy, close, onSave }) {
    const [total, setTotal] = useState(String(item.totalQty));
    const minimum = item.heldQty + item.soldQty;
    return <form onSubmit={e => {
        e.preventDefault();
        onSave({totalQty:Number(total), reason:new FormData(e.currentTarget).get('reason'), version:item.inventoryVersion});
    }}>
        <h3>{item.name} · 현재 총량 {item.totalQty}개</h3>
        <label>새 총량<input type="number" name="total" value={total} onChange={e => setTotal(e.target.value)}
            min={minimum} max={seat ? 1 : 2147483647} required /></label>
        <p className="muted">판매 {item.soldQty}개와 선점 {item.heldQty}개를 합쳐 최소 {minimum}개가 필요합니다.
            {total && Number(total) >= minimum && <b> 변경 후 잔여 {Number(total)-minimum}개</b>}</p>
        <label>조정 사유<input name="reason" maxLength="500" required /></label>
        <FormButtons close={close} busy={busy} label="재고 저장"/>
    </form>;
}
