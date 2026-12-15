ALTER TABLE site ADD COLUMN published_name text;
ALTER TABLE site ADD COLUMN published_description text;
UPDATE site SET published_name=name, published_description=description
WHERE publication_state='PUBLISHED';
ALTER TABLE site ADD CONSTRAINT published_site_has_config CHECK (
    publication_state='DRAFT' OR (published_name IS NOT NULL AND published_description IS NOT NULL)
);

ALTER TABLE movie ADD COLUMN site_id uuid REFERENCES site(id);
UPDATE movie SET site_id=(SELECT id FROM site WHERE slug='cinema');
ALTER TABLE movie ALTER COLUMN site_id SET NOT NULL;
ALTER TABLE screening ADD COLUMN site_id uuid;
UPDATE screening s SET site_id=e.site_id FROM sales_event e WHERE e.id=s.event_id;
ALTER TABLE screening ALTER COLUMN site_id SET NOT NULL;
ALTER TABLE screening DROP CONSTRAINT screening_movie_slug_fkey;
ALTER TABLE movie DROP CONSTRAINT movie_pkey;
ALTER TABLE movie ADD PRIMARY KEY (site_id, slug);
ALTER TABLE screening ADD FOREIGN KEY (site_id, movie_slug) REFERENCES movie(site_id, slug);
ALTER TABLE sales_event ADD UNIQUE (site_id, id);
ALTER TABLE screening ADD FOREIGN KEY (site_id, event_id) REFERENCES sales_event(site_id, id);
