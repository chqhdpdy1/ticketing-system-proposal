import React, { useState } from 'react';
import { request } from '../api';

export const publicationLabels = { PUBLISHED: '공개', DRAFT: '초안', UNPUBLISHED: '공개 중지' };

export default function SiteSettings({ site, csrf, saved }) {
    const path = '/api/admin/sites/' + site.id;
    const [name, setName] = useState(site.name);
    const [description, setDescription] = useState(site.description);
    const [message, setMessage] = useState('');
    const [error, setError] = useState('');
    const [latest, setLatest] = useState(null);
    const [busy, setBusy] = useState(false);
    const dirty = name !== site.name || description !== site.description;
    const published = site.publicationState === 'PUBLISHED';

    async function apply(action) {
        setBusy(true);
        setMessage('');
        setError('');
        setLatest(null);
        try {
            const save = action === 'config';
            const current = await request(path + '/' + action, {
                method: save ? 'PATCH' : 'POST', csrf,
                body: save ? { name, description, version: site.version } : { version: site.version }
            });
            saved(current);
            setName(current.name);
            setDescription(current.description);
            setMessage(save ? '초안을 저장했습니다.' : action === 'publish' ? '사이트를 게시했습니다.' : '사이트 공개를 중지했습니다.');
        } catch (failure) {
            setError(failure.message);
            if (failure.status === 409) {
                try { setLatest(await request(path + '/config')); }
                catch (reloadFailure) { setError(reloadFailure.message); }
            }
        } finally { setBusy(false); }
    }

    return <section className="panel publication-settings">
        <h2>사이트 설정</h2>
        <p className="muted">초안 저장 후 미리보고, 준비되면 게시하세요.</p>
        <form onSubmit={event => { event.preventDefault(); apply('config'); }}>
            <label>사이트 이름<input value={name} onChange={event => setName(event.target.value)} maxLength={80} disabled={busy} required /></label>
            <label>홈 소개<textarea value={description} onChange={event => setDescription(event.target.value)}
                maxLength={300} rows={3} disabled={busy} /></label>
            <button className="primary" disabled={busy || !dirty || !!latest}>초안 저장</button>
        </form>
        <div className="publication-actions">
            <a className="quiet" href={'/admin/preview/' + site.id} target="_blank" rel="noopener">저장된 초안 미리보기</a>
            <button type="button" className="primary" disabled={busy || dirty || !!latest}
                onClick={() => apply('publish')}>{published ? '새 초안 게시' : '게시'}</button>
            {published && <>
                <a href={'/s/' + site.slug} target="_blank" rel="noopener">공개 페이지 열기</a>
                <button className="quiet" type="button" disabled={busy || dirty || !!latest} onClick={() => {
                    if (window.confirm('공개 사이트와 신규 구매 접수를 닫을까요?')) apply('unpublish');
                }}>공개 중지</button>
            </>}
        </div>
        {message && <p role="status">{message}</p>}
        {error && <p className="error" role="alert">{error}</p>}
        {latest && <div className="publication-conflict">
            <p><strong>서버의 최신 설정</strong> · {publicationLabels[latest.publicationState]}</p>
            <p>{latest.name} · {latest.description || '홈 소개 없음'}</p>
            <button type="button" className="quiet" onClick={() => {
                saved(latest);
                setLatest(null);
                setError('');
                setMessage('최신 버전을 불러왔습니다. 입력 내용을 확인한 뒤 다시 저장하세요.');
            }}>최신 버전으로 계속 편집</button>
        </div>}
    </section>;
}
