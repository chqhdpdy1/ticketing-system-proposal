-- Keep historical events intact, even when the recorded sale ends after the screening.
-- A non-screening sale uses its own close_at (PostgreSQL LEAST ignores NULL).
CREATE VIEW sales_event_window AS
SELECT w.*, w.open_at <= statement_timestamp() AND NOT w.closed AS is_open
FROM (
    SELECT e.id, e.site_id, e.domain_key, e.title, e.queue_epoch, e.open_at,
           LEAST(e.close_at, s.starts_at) AS close_at,
           COALESCE(s.sale_closed, false) AS sale_closed,
           COALESCE(s.sale_closed, false) OR LEAST(e.close_at, s.starts_at) <= statement_timestamp() AS closed,
           s.id AS screening_id, s.movie_slug, s.movie_title, s.auditorium, s.starts_at
    FROM sales_event e LEFT JOIN screening s ON s.event_id=e.id AND s.site_id=e.site_id
) w;
