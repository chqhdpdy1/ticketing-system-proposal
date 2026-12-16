import React, { useRef } from 'react';
import { Glyph } from './Controls';
import './photo.css';

const maxFileBytes = 10 * 1024 * 1024;
const maxPixels = 24_000_000;
const maxEdge = 1200;
const jpegPrefix = 'data:image/jpeg;base64,';
const maxDataUrlLength = jpegPrefix.length + 4 * Math.floor(1024 * 1024 / 3);

async function preparePhoto(file) {
    if (file.size > maxFileBytes) throw new Error('10MB 이하의 사진을 선택하세요.');
    // Check the contents as well as the file picker's type filter before decoding.
    const header = String.fromCharCode(...new Uint8Array(await file.slice(0, 12).arrayBuffer()));
    const supported = header.startsWith('\xff\xd8\xff') || header.startsWith('\x89PNG\r\n\x1a\n')
        || (header.startsWith('RIFF') && header.endsWith('WEBP'));
    if (!supported) throw new Error('JPG, PNG, WebP 형식의 사진을 선택하세요.');

    const image = await createImageBitmap(file).catch(() => {
        throw new Error('사진을 읽을 수 없습니다. 다른 파일을 선택하세요.');
    });
    try {
        if (image.width * image.height > maxPixels) throw new Error('2,400만 화소 이하의 사진을 선택하세요.');
        const scale = Math.min(1, maxEdge / Math.max(image.width, image.height));
        const canvas = document.createElement('canvas');
        canvas.width = Math.max(1, Math.round(image.width * scale));
        canvas.height = Math.max(1, Math.round(image.height * scale));
        const context = canvas.getContext('2d');
        context.fillStyle = '#fff';
        context.fillRect(0, 0, canvas.width, canvas.height);
        context.imageSmoothingQuality = 'high';
        context.drawImage(image, 0, 0, canvas.width, canvas.height);
        for (const quality of [0.86, 0.75, 0.62]) {
            const result = canvas.toDataURL('image/jpeg', quality);
            if (result.startsWith(jpegPrefix) && result.length <= maxDataUrlLength) return result;
        }
        throw new Error('사진 용량을 줄일 수 없습니다. 더 작은 사진을 선택하세요.');
    } finally {
        image.close();
    }
}

export function Thumbnail({ src, preview = '' }) {
    return <span className={'ops-photo' + (preview ? ' ops-photo-preview' : '')}>
        {src ? <img src={src} alt={preview}/> :
            <svg width={preview ? 26 : 18} viewBox="0 0 24 24" fill="none" stroke="currentColor"
                strokeWidth="1.6" strokeLinejoin="round" aria-hidden="true">
                <rect x="3" y="4" width="18" height="16" rx="3"/>
                <path d="m3 16 5-5 5 5 3-3 5 5"/>
                <circle cx="15.5" cy="8.5" r="1.5"/>
            </svg>}
    </span>;
}

export function PhotoField({ original, photo, change, busy, label, name = 'photo' }) {
    const fileInput = useRef(null);
    const src = photo.value ?? original;
    async function select(event) {
        const file = event.target.files[0];
        if (!file || photo.pending || busy) return;
        event.target.value = '';
        change({ value: photo.value, pending: true });
        try {
            change({ value: await preparePhoto(file) });
        } catch (failure) {
            change({ value: photo.value, error: failure.message });
        }
    }
    return <fieldset className="wide ops-photo-field" disabled={busy || photo.pending}>
        <legend>{label} <span>선택 사항</span></legend>
        <div className="ops-photo-picker">
            <Thumbnail src={src} preview={label + ' 미리보기'}/>
            <div>
                <input ref={fileInput} type="file" name={name} aria-label={label} hidden
                    accept="image/jpeg,image/png,image/webp" onChange={select}/>
                <div className="ops-cluster">
                    <button type="button" onClick={() => fileInput.current.click()}>
                        <Glyph name={src ? 'edit' : 'plus'} size={15}/>
                        {photo.pending ? '사진 준비 중…' : src ? '사진 변경' : '사진 선택'}
                    </button>
                    {photo.error ? <button type="button" onClick={() => change({value: photo.value})}>선택 취소</button>
                        : src ? <button type="button" className="danger" onClick={() => change({value: original ? '' : undefined})}>사진 삭제</button>
                        : original && <button type="button" onClick={() => change({})}>되돌리기</button>}
                </div>
                <small aria-live="polite">{photo.value === '' ? '저장하면 기존 사진이 삭제됩니다.'
                    : 'JPG, PNG, WebP · 10MB 이하'}</small>
            </div>
        </div>
        {photo.error && <p role="alert">{photo.error}</p>}
    </fieldset>;
}
