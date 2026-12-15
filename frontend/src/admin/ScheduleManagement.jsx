import React, { useEffect, useState } from 'react';
import { request } from '../api';
import './schedule.css';

const seoulTime = new Intl.DateTimeFormat('sv-SE', {
    timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
});

export default function ScheduleManagement({ siteId, csrf }) {
    return <CinemaSchedule key={siteId} siteId={siteId} csrf={csrf} />;
}

function CinemaSchedule({ siteId, csrf }) {
    const base = '/api/admin/sites/' + siteId + '/cinema';
    const [data, setData] = useState(null);
    const [message, setMessage] = useState('');
    const [error, setError] = useState('');
    const [busy, setBusy] = useState(false);
    const [movieId, setMovieId] = useState('');
    const [showId, setShowId] = useState('');
    const [revision, setRevision] = useState(0);

    useEffect(() => {
        let current = true;
        request(base).then(value => { if (current) setData(value); })
            .catch(failure => { if (current) setError(failure.message); });
        return () => { current = false; };
    }, [base]);

    async function save(path, method, body, notice) {
        setBusy(true);
        setError('');
        setMessage('');
        try {
            const result = await request(base + path, { method, csrf, body });
            setMessage(notice);
            setData(await request(base));
            if (result?.slug) setMovieId(result.slug);
            if (result?.id) setShowId(result.id);
            setRevision(value => value + 1);
        } catch (failure) { setError(failure.message); }
        finally { setBusy(false); }
    }

    const movie = data?.movies.find(entry => entry.slug === movieId);
    const show = data?.sessions.find(entry => entry.id === showId);
    const activeMovies = data?.movies.filter(entry => !entry.archived);
    return <section className="panel schedule-management">
        <h2>작품과 상영 일정</h2>
        {error && <p className="error" role="alert">{error}</p>}
        {message && <p role="status">{message}</p>}
        {!data && !error && <p role="status">일정을 불러오는 중입니다.</p>}
        {data && <div className="schedule-columns">
            <div>
                <h3>작품 관리</h3>
                <label>편집할 작품<select value={movieId} disabled={busy} onChange={e => setMovieId(e.target.value)}>
                    <option value="">새 작품 등록</option>
                    {data.movies.map(entry => <option key={entry.slug} value={entry.slug}>
                        {entry.title}{entry.archived ? ' · 보관됨' : ''}
                    </option>)}
                </select></label>
                <MovieForm key={movieId + ':' + revision} movie={movie} busy={busy} save={save} />
            </div>
            <div>
                <h3>상영 일정 관리</h3>
                <label>편집할 회차<select value={showId} disabled={busy} onChange={e => setShowId(e.target.value)}>
                    <option value="">새 회차 등록</option>
                    {data.sessions.map(entry => <option key={entry.id} value={entry.id}>
                        {seoulTime.format(new Date(entry.startsAt))} · {entry.auditorium} · {entry.title}
                        {entry.closed ? ' · 마감' : ''}
                    </option>)}
                </select></label>
                <ShowForm key={showId + ':' + revision} show={show} movies={activeMovies} busy={busy} save={save} />
            </div>
        </div>}
    </section>;
}

function MovieForm({ movie, busy, save }) {
    const path = movie ? '/movies/' + encodeURIComponent(movie.slug) : '/movies';
    function submit(event) {
        event.preventDefault();
        const value = Object.fromEntries(new FormData(event.currentTarget));
        value.slug = movie?.slug ?? value.slug;
        for (const key of ['minutes','popularity','artwork']) value[key] = Number(value[key]);
        save(path, movie ? 'PUT' : 'POST', value, '작품 정보를 저장했습니다.');
    }
    return <form onSubmit={submit}><fieldset disabled={busy || movie?.archived}>
        <label>작품 주소<input name="slug" required readOnly={!!movie} maxLength="100"
            pattern="[a-z0-9]+(-[a-z0-9]+)*" placeholder="예: summer-road" defaultValue={movie?.slug} /></label>
        <label>제목<input name="title" required maxLength="160" defaultValue={movie?.title} /></label>
        <label>장르<input name="genre" required maxLength="80" defaultValue={movie?.genre} /></label>
        <label>상영 시간(분)<input type="number" name="minutes" required min="1" max="600" defaultValue={movie?.minutes ?? 100} /></label>
        <label>관람 등급<input name="rating" required maxLength="32" defaultValue={movie?.rating ?? '전체'} /></label>
        <label>소개<textarea name="synopsis" required maxLength="5000" rows="3" defaultValue={movie?.synopsis} /></label>
        <label>표시 순위<input type="number" name="popularity" required min="1" max="10000" defaultValue={movie?.popularity ?? 10} /></label>
        <label>포스터<select name="artwork" defaultValue={movie?.artwork ?? 0}>
            <option value="0">밤하늘</option><option value="1">빗속의 거리</option><option value="2">여름 여행</option>
        </select></label>
        <button className="primary">{movie ? '작품 수정' : '작품 등록'}</button>
        {movie && !movie.archived && <button className="quiet" type="button" onClick={() => {
            if (window.confirm('이 작품을 공개 목록에서 보관 처리할까요?')) save(path,'DELETE',undefined,'작품을 보관했습니다.');
        }}>작품 보관</button>}
    </fieldset></form>;
}

function ShowForm({ show, movies, busy, save }) {
    const path = show ? '/screenings/' + show.id : '/screenings';
    function submit(event) {
        event.preventDefault();
        const values = new FormData(event.currentTarget);
        const body = {
            movieSlug: values.get('movieSlug'), auditorium: values.get('auditorium'),
            startsAt: values.get('startsAt') + ':00+09:00'
        };
        if (!show) {
            body.seatCount = Number(values.get('seatCount'));
            body.price = Number(values.get('price'));
        }
        save(path,show ? 'PUT' : 'POST',body,'상영 일정을 저장했습니다.');
    }
    if (!movies.length && !show) return <p>먼저 작품을 등록하세요.</p>;
    return <form onSubmit={submit}><fieldset disabled={busy || show?.closed}>
        <label>상영 작품<select name="movieSlug" required defaultValue={show?.movieSlug ?? ''}>
            <option value="" disabled>작품 선택</option>
            {show && !movies.some(entry => entry.slug === show.movieSlug) &&
                <option value={show.movieSlug}>{show.title}</option>}
            {movies.map(entry => <option value={entry.slug} key={entry.slug}>{entry.title}</option>)}
        </select></label>
        <label>상영관<input name="auditorium" required maxLength="80" defaultValue={show?.auditorium ?? '1관'} /></label>
        <label>상영 시작(한국 시간)<input name="startsAt" type="datetime-local" required
            defaultValue={show ? seoulTime.format(new Date(show.startsAt)).replace(' ','T') : ''} /></label>
        {show ? <p>등록 좌석 {show.seatCount}석</p> : <>
            <label>좌석 수<input type="number" name="seatCount" required min="1" max="156" defaultValue="18" /></label>
            <label>좌석당 가격(원)<input type="number" name="price" required min="0" max="10000000" defaultValue="12000" /></label>
        </>}
        <button className="primary">{show ? '일정 수정' : '회차 등록'}</button>
        {show && !show.closed && <button className="quiet" type="button" onClick={() => {
            if (window.confirm('이 회차의 신규 판매를 마감할까요? 기존 선점과 예매는 유지됩니다.'))
                save(path,'DELETE',undefined,'회차 판매를 마감했습니다.');
        }}>판매 마감</button>}
    </fieldset></form>;
}
