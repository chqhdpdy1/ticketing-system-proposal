-- The same movie slug can exist at multiple independent cinemas. Existing artwork remains the fallback.
CREATE TABLE movie_poster (
    site_id uuid NOT NULL,
    movie_slug text NOT NULL,
    poster_id uuid NOT NULL UNIQUE,
    content_type text NOT NULL CHECK (content_type IN ('image/jpeg','image/png')),
    image_bytes bytea NOT NULL CHECK (octet_length(image_bytes) BETWEEN 1 AND 6291456),
    PRIMARY KEY (site_id, movie_slug),
    FOREIGN KEY (site_id, movie_slug) REFERENCES movie(site_id, slug) ON DELETE CASCADE
);
