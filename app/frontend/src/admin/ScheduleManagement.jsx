import React, { useEffect, useRef, useState } from 'react';
import { request } from '../api';
import { Artwork } from '../storefront/Display';
import { PhotoField } from './PhotoField';
import { Dialog, Empty, FormButtons, Glyph, Pager, Pill, stamp } from './Controls';
import './schedule.css';

const MOVIE_PAGE = 3;
const SHOW_PAGE = 8;
const ALL = { movie: '', day: '', status: '' };
const localTime = value => stamp(value).replaceAll('.', '-').replace(' ', 'T');
const moviePath = movie => movie ? '/movies/' + encodeURIComponent(movie.slug) : '/movies';
const showPath = show => show ? '/screenings/' + show.id : '/screenings';

function byStart(a, b) {
    // Upcoming screenings first, then the most recently closed screenings.
    if (a.closed !== b.closed) return a.closed ? 1 : -1;
    const difference = Date.parse(a.startsAt) - Date.parse(b.startsAt);
    return a.closed ? -difference : difference;
}

export default function ScheduleManagement({ siteId, csrf }) {
    const base = '/api/admin/sites/' + siteId + '/cinema';
    const [data, setData] = useState(null);
    const [dialog, setDialog] = useState(null);
    const [notice, setNotice] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const [moviePage, setMoviePage] = useState(0);
    const [showPage, setShowPage] = useState(0);
    const showList = useRef(null);
    const [filter, setFilter] = useState(ALL);

    useEffect(() => {
        let current = true;
        request(base).then(value => { if (current) setData(value); })
            .catch(failure => { if (current) setError(failure.message); });
        return () => { current = false; };
    }, [base]);

    function open(action, entry) {
        setNotice('');
        setError('');
        setDialog(action ? { action, entry } : null);
    }

    function filterShows(next) {
        setFilter(next);
        setShowPage(0);
    }

    async function save(path, method, body, message) {
        setBusy(true);
        setError('');
        try {
            const result = await request(base + path, { method, csrf, body });
            // Close a successful edit even if reloading the list fails.
            setDialog(null);
            setNotice(message);
            const updated = await request(base);
            setData(updated);
            if (result?.slug) {
                const index = updated.movies.findIndex(movie => movie.slug === result.slug);
                setMoviePage(Math.max(0, Math.floor(index / MOVIE_PAGE)));
            } else if (result?.id) {
                const index = updated.sessions.slice().sort(byStart).findIndex(show => show.id === result.id);
                setFilter(ALL);
                setShowPage(Math.max(0, Math.floor(index / SHOW_PAGE)));
            }
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }

    if (!data) return error ? <p role="alert">{error}</p> : <p className="muted">상영 일정을 불러오고 있습니다.</p>;
    const { movies, sessions } = data;
    const available = movies.filter(movie => !movie.archived);
    const shows = sessions.filter(show =>
        (!filter.movie || show.movieSlug === filter.movie) &&
        (!filter.day || localTime(show.startsAt).slice(0, 10) === filter.day) &&
        (!filter.status || show.closed === (filter.status === 'closed'))
    ).sort(byStart);
    const page = Math.min(showPage, Math.max(0, Math.ceil(shows.length / SHOW_PAGE) - 1));
    const options = { busy, error, save, close: () => open(null) };
    const selected = dialog?.entry;
    return <>
        {notice && <p role="status">{notice}</p>}
        {error && !dialog && <p role="alert">{error}</p>}
        <section className="ops-box">
            <div className="ops-row">
                <h2>등록 작품 <span className="screen-count">{movies.length}편</span></h2>
                <button className="primary" disabled={busy} onClick={() => open('movie')}><Glyph name="plus"/>작품 등록</button>
            </div>
            {!movies.length ? <Empty icon="movie" title="아직 등록된 작품이 없습니다">
                <p>작품을 등록하면 상영관과 시간을 정할 수 있어요.</p>
            </Empty> : <div className="screen-movies">
                {movies.slice(moviePage * MOVIE_PAGE, (moviePage + 1) * MOVIE_PAGE).map(movie =>
                    <article key={movie.slug}>
                        <Artwork movie={movie}/>
                        <div>
                            <h3 title={movie.title}>{movie.title}</h3>
                            <p className="muted">{movie.genre} · {movie.minutes}분 · {movie.rating}</p>
                            <div className="ops-cluster screen-actions">
                                {movie.archived ? <Pill>보관됨</Pill> : <button className="plain"
                                    onClick={() => {
                                        filterShows({ ...ALL, movie: movie.slug });
                                        showList.current.focus();
                                    }}>
                                    <Glyph name="schedule" size={14}/>회차 보기</button>}
                                <button className="plain" disabled={busy} onClick={() => open('movie', movie)}>
                                    {movie.archived ? '상세' : '수정'}</button>
                                {!movie.archived && <button className="plain" disabled={busy}
                                    onClick={() => open('archive', movie)}>보관</button>}
                            </div>
                        </div>
                    </article>)}
            </div>}
            <Pager page={moviePage} change={setMoviePage} count={Math.ceil(movies.length / MOVIE_PAGE)}
                more={(moviePage + 1) * MOVIE_PAGE < movies.length}/>
        </section>
        <section className="ops-box">
            <div className="ops-row">
                <h2 tabIndex={-1} ref={showList}>상영 회차 <span className="screen-count">{shows.length}회</span></h2>
                <button className="primary" disabled={busy || !available.length} onClick={() => open('show')}>
                    <Glyph name="plus"/>회차 등록</button>
            </div>
            {!!sessions.length && <div className="screen-filters">
                <select aria-label="작품 선택" value={filter.movie} onChange={e => filterShows({ ...filter, movie: e.target.value })}>
                    <option value="">전체 작품</option>
                    {movies.map(movie => <option key={movie.slug} value={movie.slug}>{movie.title}{movie.archived && ' · 보관됨'}</option>)}
                </select>
                <input type="date" aria-label="상영일" value={filter.day} onChange={e => filterShows({ ...filter, day: e.target.value })}/>
                <select aria-label="판매 상태" value={filter.status} onChange={e => filterShows({ ...filter, status: e.target.value })}>
                    <option value="">전체 상태</option><option value="open">마감 전</option><option value="closed">마감</option>
                </select>
                <button className="plain" onClick={() => filterShows(ALL)}>초기화</button>
            </div>}
            {shows.length ? <div className="ops-table screen-table">
                <table aria-label="상영 회차">
                    <thead><tr><th>상영 시작 (한국 시간)</th><th>작품명</th><th>상영관</th><th>등록 좌석</th><th>판매 상태</th><th>관리</th></tr></thead>
                    <tbody>{shows.slice(page * SHOW_PAGE, (page + 1) * SHOW_PAGE).map(show =>
                        <tr key={show.id}>
                            <td><time dateTime={show.startsAt}>{stamp(show.startsAt)}</time></td>
                            <td><strong>{show.title}</strong></td>
                            <td>{show.auditorium}</td>
                            <td>{show.seatCount}석</td>
                            <td>{show.closed ? <Pill>마감</Pill> : <Pill tone="green">마감 전</Pill>}</td>
                            <td>{show.closed ? '—' : <div className="ops-cluster screen-actions">
                                <button disabled={busy} onClick={() => open('show', show)}>수정</button>
                                <button disabled={busy} onClick={() => open('close', show)}>마감</button>
                            </div>}</td>
                        </tr>)}</tbody>
                </table>
            </div> : <Empty icon="schedule" title={sessions.length ? '조건에 맞는 회차가 없습니다' : '아직 등록된 회차가 없습니다'}>
                <p>{sessions.length ? '작품, 상영일 또는 판매 상태를 바꿔 보세요.' :
                    available.length ? '회차를 등록하면 좌석이 자동으로 생성됩니다.' : '먼저 상영할 작품을 등록해 주세요.'}</p>
            </Empty>}
            <Pager page={page} change={setShowPage} count={Math.ceil(shows.length / SHOW_PAGE)}
                more={(page + 1) * SHOW_PAGE < shows.length}/>
        </section>
        {dialog?.action === 'movie' && <MovieDialog {...options} movie={selected}/>}
        {dialog?.action === 'show' && <ShowDialog {...options} show={selected} movies={available} initial={filter.movie}/>}
        {(dialog?.action === 'archive' || dialog?.action === 'close') &&
            <ConfirmDialog {...options} archive={dialog.action === 'archive'} entry={selected}/>}
    </>;
}

function MovieDialog({ movie, busy, close, error, save }) {
    const title = movie?.archived ? '보관 작품 상세' : movie ? '작품 수정' : '작품 등록';
    const [photo, setPhoto] = useState({});
    const blocked = busy || movie?.archived || photo.pending || !!photo.error;
    function submit(event) {
        event.preventDefault();
        if (blocked) return;
        const fields = new FormData(event.currentTarget);
        fields.delete('poster');
        const value = Object.fromEntries(fields);
        for (const key of ['minutes', 'popularity']) value[key] = Number(value[key]);
        // Keep the existing fallback for older titles if an uploaded poster is removed.
        value.artwork = movie?.artwork ?? 0;
        if (photo.value !== undefined) value.posterDataUrl = photo.value;
        save(moviePath(movie), movie ? 'PUT' : 'POST', value, '작품 정보를 저장했습니다.');
    }
    return <Dialog title={title} close={close} busy={busy}>
        <form onSubmit={submit}>
            <fieldset className="ops-fields screen-form" disabled={busy || movie?.archived}>
                {movie?.archived ? <div className="wide screen-archived"><Artwork movie={movie}/></div> :
                    <PhotoField label="포스터" name="poster" original={movie?.posterUrl}
                        photo={photo} change={setPhoto} busy={busy}/>}
                <label>작품명<input name="title" required maxLength="160" defaultValue={movie?.title}/></label>
                <label>작품 주소<input name="slug" required readOnly={!!movie} maxLength="100"
                    pattern="[a-z0-9]+(-[a-z0-9]+)*" placeholder="예) summer-road" defaultValue={movie?.slug}
                    title="영문 소문자와 숫자를 사용하고 단어 사이는 하이픈으로 연결하세요."/></label>
                <label>장르<input name="genre" required maxLength="80" defaultValue={movie?.genre}/></label>
                <label>관람 등급<input name="rating" required maxLength="32" defaultValue={movie?.rating ?? '전체'}/></label>
                <label>상영 시간(분)<input type="number" name="minutes" required min="1" max="600" defaultValue={movie?.minutes ?? 100}/></label>
                <label>표시 순위<input type="number" name="popularity" required min="1" max="10000" defaultValue={movie?.popularity ?? 10}/></label>
                <label className="wide">작품 소개<textarea name="synopsis" required maxLength="5000" rows="3" defaultValue={movie?.synopsis}/></label>
            </fieldset>
            {error && <p role="alert">{error}</p>}
            {!movie?.archived && <FormButtons close={close} busy={busy} disabled={blocked} label={title}/>}
        </form>
    </Dialog>;
}

function ShowDialog({ show, movies, initial, busy, close, error, save }) {
    const title = show ? '회차 수정' : '회차 등록';
    const selected = show?.movieSlug ?? (movies.some(movie => movie.slug === initial) ? initial : '');
    function submit(event) {
        event.preventDefault();
        const body = Object.fromEntries(new FormData(event.currentTarget));
        body.startsAt += ':00+09:00';
        if (!show) {
            body.seatCount = Number(body.seatCount);
            body.price = Number(body.price);
        }
        save(showPath(show), show ? 'PUT' : 'POST', body, '상영 일정을 저장했습니다.');
    }
    return <Dialog title={title} close={close} busy={busy}>
        <form onSubmit={submit}>
            <fieldset className="ops-fields screen-form" disabled={busy}>
                <label className="wide">상영 작품<select name="movieSlug" required defaultValue={selected}>
                    <option value="" disabled>작품 선택</option>
                    {movies.map(movie => <option key={movie.slug} value={movie.slug}>{movie.title}</option>)}
                </select></label>
                <label>상영관<input name="auditorium" required maxLength="80" defaultValue={show?.auditorium ?? '1관'}/></label>
                <label>상영 시작(한국 시간)<input name="startsAt" type="datetime-local" required
                    defaultValue={show ? localTime(show.startsAt) : ''}/></label>
                {show ? <p className="wide muted">등록 좌석 {show.seatCount}석 · 선점하거나 예매한 좌석이 있으면 일정을 바꿀 수 없습니다.</p> : <>
                    <label>좌석 수<input type="number" name="seatCount" required min="1" max="156" defaultValue="18"/></label>
                    <label>좌석당 가격(원)<input type="number" name="price" required min="0" max="10000000" defaultValue="12000"/></label>
                </>}
            </fieldset>
            {error && <p role="alert">{error}</p>}
            <FormButtons close={close} busy={busy} label={title}/>
        </form>
    </Dialog>;
}

function ConfirmDialog({ archive, entry, busy, close, error, save }) {
    const title = archive ? '작품 보관' : '판매 마감';
    function confirm(event) {
        event.preventDefault();
        save(archive ? moviePath(entry) : showPath(entry), 'DELETE', undefined,
            archive ? '작품을 보관했습니다.' : '회차 판매를 마감했습니다.');
    }
    return <Dialog title={title} close={close} busy={busy}>
        <form onSubmit={confirm}>
            <h3>{entry.title}</h3>
            {!archive && <p>{stamp(entry.startsAt)} · {entry.auditorium}</p>}
            <p className="muted">{archive ? '공개 목록에서 작품이 사라집니다. 보관한 작품은 다시 공개할 수 없습니다.'
                : '이 회차의 신규 예매를 마감합니다. 기존 선점과 예매는 유지됩니다.'}</p>
            {error && <p role="alert">{error}</p>}
            <div className="ops-form-buttons">
                <button type="button" disabled={busy} onClick={close}>취소</button>
                <button type="submit" disabled={busy} className="danger">{title}</button>
            </div>
        </form>
    </Dialog>;
}
