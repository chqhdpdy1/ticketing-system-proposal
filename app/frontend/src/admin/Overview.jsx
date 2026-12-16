import React, { useEffect, useState } from 'react';
import { request } from '../api';
import { Glyph, Pill, Empty, OrderStatus, money, stamp } from './Controls';

function Summary({ icon, label, value, open }) {
    return <button className={'ops-metric metric-' + icon} onClick={open}>
        <span className="ops-cluster"><span className="metric-icon"><Glyph name={icon} size={19}/></span>{label}</span>
        <strong>{value}</strong>
    </button>;
}

export default function Overview({ site, go }) {
    const [data, setData] = useState(null);
    const [error, setError] = useState('');
    const cinema = site.templateKey === 'cinema';
    const product = cinema ? '좌석' : '상품';
    useEffect(() => {
        let current = true;
        const base = '/api/admin/sites/' + site.id;
        Promise.all(['overview','orders','events'].map(resource => request(base + '/' + resource)))
            .then(([summary, orders, events]) => { if (current) setData({summary,orders,events}); })
            .catch(failure => { if (current) setError(failure.message); });
        return () => { current = false; };
    }, [site.id]);
    if (error) return <p role="alert">{error}</p>;
    if (!data) return <p className="muted">운영 현황을 불러오고 있습니다.</p>;
    const { summary, orders, events } = data;
    const published = site.publicationState === 'PUBLISHED';
    const future = events.filter(e => !e.closed);
    const steps = [
        [cinema ? '작품과 회차 등록' : '판매 이벤트 등록', summary.eventCount > 0, cinema ? 'schedule' : 'products'],
        [cinema ? '판매할 좌석 확인' : '상품 등록 및 판매 시작', summary.activeItemCount > 0, 'products'],
        ['사이트 게시', published, 'settings']
    ];
    return <>
        <div className="ops-metrics">
            <Summary icon="money" label="누적 매출" value={money(summary.revenue)} open={() => go('orders')}/>
            <Summary icon="orders" label="결제 완료" value={summary.paidCount.toLocaleString() + '건'} open={() => go('orders')}/>
            <Summary icon={cinema ? 'schedule' : 'products'} label={cinema ? '예매 중인 회차' : '진행 중인 이벤트'}
                value={summary.activeEventCount.toLocaleString() + (cinema ? '회' : '개')} open={() => go(cinema ? 'schedule' : 'products')}/>
            <Summary icon="customers" label="등록 고객" value={summary.customerCount.toLocaleString() + '명'} open={() => go('customers')}/>
        </div>
        {!published && <section className="ops-box ops-steps">
            <div><h2>{site.publicationState === 'DRAFT' ? '첫 판매 준비' : '사이트 공개 중지 중'}</h2>
                <p>방문자가 구매하려면 사이트를 게시해 주세요.</p></div>
            <div>{steps.map(([label, ready, page], index) => <button key={label} onClick={() => go(page)}>
                <span className={ready ? 'complete' : ''}>{ready ? <Glyph name="check" size={15}/> : index + 1}</span>
                {label}<Glyph name="right" size={15}/></button>)}</div>
        </section>}
        {summary.failedCount > 0 && <div className="ops-row ops-alert">
            발급에 실패한 주문이 {summary.failedCount}건 있습니다.<button onClick={() => go('orders')}>주문 확인</button>
        </div>}
        <div className="ops-overview">
            <section className="ops-box">
                <div className="ops-row"><h2>최근 주문</h2>
                    <button className="plain" onClick={() => go('orders')}>전체 보기<Glyph name="right" size={14}/></button></div>
                {orders.length ? <div className="ops-table"><table><thead><tr>
                    <th>주문자</th><th>판매 항목</th><th>금액</th><th>상태</th>
                </tr></thead><tbody>{orders.slice(0,6).map(row => <tr key={row.id}>
                    <td>{row.username}<small>{(row.paidAt ?? row.orderedAt) && stamp(row.paidAt ?? row.orderedAt).slice(5)}</small></td>
                    <td>{cinema ? row.title : row.name}<small>{cinema ? row.name + ' · ' + row.quantity + '매' : row.quantity + '개'}</small></td>
                    <td>{money(row.amount)}</td><td><OrderStatus status={row.status}/></td>
                </tr>)}</tbody></table></div> : <Empty icon="orders" title="아직 주문이 없습니다"><p>주문이 접수되면 이곳에서 확인할 수 있습니다.</p></Empty>}
            </section>
            <section className="ops-box">
                <div className="ops-row"><h2>{cinema ? '다가오는 상영' : '판매 일정'}</h2>
                    <button className="plain" onClick={() => go(cinema ? 'schedule' : 'products')}>관리<Glyph name="right" size={14}/></button></div>
                {future.length ? <ul className="ops-upcoming">{future.slice(0,5).map(e => <li key={e.id}>
                    <div><b>{e.title}</b><small>{stamp(e.startsAt ?? e.closeAt).slice(5)}{cinema ? ' · ' + e.auditorium : ' 마감'}</small></div>
                    {new Date(e.openAt) > new Date() ? <Pill>예정</Pill> : <Pill tone="blue">{cinema ? '예매 기간' : '판매 기간'}</Pill>}
                </li>)}</ul> : <Empty icon="schedule" title="예정된 일정이 없습니다">
                    <button onClick={() => go(cinema ? 'schedule' : 'products')}><Glyph name="plus" size={16}/>일정 관리</button></Empty>}
            </section>
        </div>
        <div className="ops-footnote">누적 매출은 결제가 완료된 주문의 합계입니다. {product} 판매 여부와 잔여 수량은 {product}·재고에서 확인하세요.</div>
    </>;
}
