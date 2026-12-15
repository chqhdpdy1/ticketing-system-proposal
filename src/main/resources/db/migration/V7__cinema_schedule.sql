ALTER TABLE movie ADD COLUMN archived boolean NOT NULL DEFAULT false;
ALTER TABLE screening ADD COLUMN sale_closed boolean NOT NULL DEFAULT false;
ALTER TABLE screening ADD COLUMN duration_minutes integer;
UPDATE screening s SET duration_minutes=m.minutes FROM movie m WHERE m.slug=s.movie_slug;
ALTER TABLE screening ADD CHECK (duration_minutes > 0);
CREATE INDEX screening_auditorium_start ON screening(auditorium,starts_at);
